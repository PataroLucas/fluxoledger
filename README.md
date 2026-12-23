# FluxoLedger — Motor de processamento financeiro

[![Java CI](https://github.com/PataroLucas/fluxoledger/actions/workflows/ci.yml/badge.svg)](https://github.com/PataroLucas/fluxoledger/actions/workflows/ci.yml)

Motor de importação de transações financeiras em Java 17, com suporte a CSV e JSON, validação de regras monetárias, modelagem de divergências para conciliação e armazenamento transacional em PostgreSQL.

**Java 17 · Jackson · ServiceLoader · JDBC · PostgreSQL · Docker Compose · JUnit 5 · Maven**

## Como funciona

O programa recebe um arquivo de transações, seleciona o importador compatível, converte os registros para o modelo de domínio e valida os dados. Com PostgreSQL configurado, os registros são persistidos em lote antes de serem exibidos no terminal.

![Fluxo visual de importação e persistência de transações financeiras](docs/importacao.svg)

O exemplo utiliza os registros sintéticos do [arquivo de demonstração](src/test/resources/transacoes.csv). Uma importação inválida interrompe o processamento antes da persistência. Se uma operação SQL falhar, o lote sofre rollback.

## Arquitetura

```mermaid
flowchart TB
    file["Arquivo CSV ou JSON"] --> cli["LeitorTransacoes · CLI"]
    subgraph java["Aplicação Java"]
        direction TB
        cli --> loader["ServiceLoader"]
        loader -->|"CSV"| csv["ImportadorCsv"]
        loader -->|"JSON"| json["ImportadorJson · Jackson"]
        csv --> domain["Transacao · regras monetárias"]
        json --> domain
        domain -->|"Lista validada"| imported["Lote de transações"]
        imported -->|"DATABASE_URL definida"| store["TransactionStore · JDBC"]
        imported -->|"Sem DATABASE_URL"| terminal["Terminal · busca por ID"]
        store -->|"Após commit"| terminal
    end
    subgraph compose["Docker Compose"]
        db[("PostgreSQL 17")]
        data[("Volume persistente")]
        db --- data
    end
    store -->|"UPSERT em lote"| db
    domain -.->|"Dados inválidos"| invalid["Interromper importação"]
    store -.->|"Falha SQL"| rollback["ROLLBACK"]
```

| Componente | Responsabilidade |
| --- | --- |
| LeitorTransacoes | Receber o arquivo, localizar importador, exibir transações e consultar um ID |
| ServiceLoader | Descobrir importadores registrados sem alterar o fluxo principal |
| ImportadorCsv e ImportadorJson | Interpretar os formatos e construir os objetos de domínio |
| Transacao, Lancamento e Divergencia | Modelar os registros financeiros e regras de valores e moedas |
| TransactionStore | Criar a tabela, persistir o lote via JDBC e consultar por ID |

## Modelagem de domínio e dados

Os registros imutáveis de Java separam uma transação de um lançamento de referência. A classe `Divergencia` calcula a diferença entre os valores quando ambos possuem a mesma moeda.

```mermaid
classDiagram
    class Identificavel {
        <<interface>>
        +id() String
    }
    class Transacao {
        String id
        TipoTransacao type
        BigDecimal value
        Currency currency
    }
    class Lancamento {
        String id
        String transacaoId
        BigDecimal value
        Currency currency
    }
    class TipoTransacao {
        <<enumeration>>
        SAQUE
        DEPOSITO
    }
    class Divergencia {
        Transacao transacao
        Lancamento lancamento
        +diferenca() BigDecimal
    }
    Identificavel <|.. Transacao
    Identificavel <|.. Lancamento
    Transacao --> TipoTransacao
    Divergencia --> Transacao
    Divergencia --> Lancamento
```

A tabela persistida atualmente é `transactions`. Os lançamentos e as divergências já estão representados no domínio Java, enquanto sua persistência e o fluxo completo de conciliação são evoluções previstas.

```mermaid
erDiagram
    TRANSACTIONS {
        text id PK
        text kind "SAQUE ou DEPOSITO"
        numeric amount "Valor positivo"
        char currency "Código ISO de 3 caracteres"
    }
```

- `BigDecimal` preserva a precisão decimal, com validação da escala conforme a moeda e sem arredondamento automático
- Transações exigem ID, tipo, valor positivo e moeda válida
- O ID é a chave primária do PostgreSQL. Uma nova importação com o mesmo ID atualiza o registro existente por meio de `ON CONFLICT DO UPDATE`

Veja as classes [Transacao](src/main/java/app/Transacao.java), [Divergencia](src/main/java/app/Divergencia.java) e [TransactionStore](src/main/java/app/TransactionStore.java).

## Fluxo de importação

```mermaid
sequenceDiagram
    actor U as Terminal
    participant L as LeitorTransacoes
    participant I as Importador selecionado
    participant S as TransactionStore
    participant DB as PostgreSQL

    U->>L: Caminho do arquivo
    L->>L: Descobrir importador compatível
    L->>I: Importar CSV ou JSON
    I->>I: Ler e validar transações
    alt Arquivo ou registro inválido
        I-->>L: Exceção
        L-->>U: Erro de importação
    else Lote válido
        I-->>L: Lista de transações
        opt DATABASE_URL configurada
            L->>S: save(lista)
            S->>DB: BEGIN
            S->>DB: UPSERT em lote por ID
            alt Lote gravado
                S->>DB: COMMIT
                S-->>L: Persistência concluída
            else Falha SQL
                S->>DB: ROLLBACK
                S-->>L: Exceção, encerra execução
            end
        end
        Note over L,U: Em caso de sucesso, exibe a lista e aceita busca por ID no terminal.
    end
```

A escrita só começa após a leitura e validação do arquivo. A transação JDBC desativa o autocommit para executar o lote e chama `commit()` ao final ou `rollback()` diante de uma exceção SQL.

## Executar localmente

Pré-requisitos: Java 17+, Maven e Docker com Compose.

```bash
docker compose up -d --wait
export DATABASE_URL=jdbc:postgresql://localhost:5434/fluxoledger
export DATABASE_USER=app DATABASE_PASSWORD=local-dev
mvn test
mvn compile dependency:build-classpath -Dmdep.outputFile=classpath.txt
java -cp "target/classes:$(cat classpath.txt)" app.LeitorTransacoes src/test/resources/transacoes.csv
```

O PostgreSQL utiliza um volume persistente e é acessível pela porta local 5434. Sem `DATABASE_URL`, a CLI importa e consulta os dados em memória.

## Exemplo prático

Conteúdo de um CSV:

```csv
id,type,value,currency
T1,deposito,150.50,BRL
T2,saque,40,BRL
```

O mesmo conteúdo JSON:

```json
{
  "transacao": [
    {"id": "T1", "type": "deposito", "value": 150.50, "currency": "BRL"},
    {"id": "T2", "type": "saque", "value": 40, "currency": "BRL"}
  ]
}
```

| ID | Tipo normalizado | Valor | Moeda |
| --- | --- | ---: | --- |
| T1 | DEPOSITO | 150,50 | BRL |
| T2 | SAQUE | 40,00 | BRL |

Após a importação com PostgreSQL, a saída informa que duas transações foram persistidas. Digite `T1` no terminal para consultar o registro importado. A busca interativa usa a lista em memória do arquivo atual.

Para adicionar um formato, implemente `ImportadorTransacoes` e registre o importador em [META-INF/services](src/main/resources/META-INF/services/app.ImportadorTransacoes).

## Testes e integração contínua

Os [17 testes do leitor](src/test/java/app/LeitorTransacoesTest.java) verificam a descoberta de importadores, importação de CSV e JSON, busca, regras de campos e precisão monetária. O [teste JDBC](src/test/java/app/TransactionStoreTest.java) verifica persistência e atualização por ID no PostgreSQL.

O [GitHub Actions](https://github.com/PataroLucas/fluxoledger/actions) sobe o banco com Docker Compose e executa `mvn verify` em pushes e pull requests.

## Escopo do protótipo

Projeto educacional, com arquivos de exemplo sintéticos. A versão atual executa importação, validação e consulta por linha de comando. A conciliação completa entre fontes, relatórios de divergências e uma API HTTP estão previstos para evoluções futuras. O projeto não executa operações financeiras reais.
