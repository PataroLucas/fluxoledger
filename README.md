# FluxoLedger — Motor de processamento financeiro

[![Java CI](https://github.com/PataroLucas/fluxoledger/actions/workflows/ci.yml/badge.svg)](https://github.com/PataroLucas/fluxoledger/actions/workflows/ci.yml)

CLI Java 17 para importar transações e conciliar snapshots independentes de extrato e ERP, preservar decisões por lote e exportar relatório reproduzível.

**Java 17 · Jackson · ServiceLoader · JDBC · PostgreSQL · Docker Compose · JUnit 5 · Maven**

## Como funciona

1. **Importar.** O FluxoLedger lê o CSV do extrato e o JSON do ERP em lotes separados. Cada linha recebe uma posição para que a decisão possa ser rastreada até o arquivo de origem.
2. **Conciliar.** O motor procura primeiro o vínculo explícito pelo ID externo. Quando ele não é informado, tenta uma associação única por referência, data e tipo. O relatório identifica correspondências, diferenças, ausências, ambiguidades e duplicatas.
3. **Consultar e corrigir.** Cada execução tem um UUID. A CLI pode listar execuções, recuperar o relatório armazenado ou comparar uma correção vinculada com sua predecessora. O mesmo par de arquivos reutiliza a execução existente.

![Conciliação de extrato CSV e ERP JSON, com armazenamento em PostgreSQL e comandos para listar, recuperar e comparar execuções](docs/importacao.svg)

As entradas de demonstração são sintéticas: [extrato CSV](examples/extrato.csv) e [ERP JSON](examples/interno.json). Um arquivo estruturalmente inválido interrompe a execução. Uma linha legível com campo inválido aparece como `INVALID` no relatório. A CLI também aceita o modo legado de um único arquivo, com busca interativa por ID.

## Executar localmente

Use Java 17 ou 21 e Maven. Para conciliar e consultar relatórios, use também Docker com Compose e `jq`. Execute os comandos a partir da raiz do repositório, em Bash ou outro shell compatível.

### Compilar e preparar o comando

```bash
mvn -B compile dependency:build-classpath -Dmdep.outputFile=target/cp.txt
run_ledger() {
  java -cp "target/classes:$(cat target/cp.txt)" app.LeitorTransacoes "$@"
}
```

### Subir o PostgreSQL para conciliação

```bash
export COMPOSE_PROJECT_NAME=fl_demo_$$ FL_PG_PORT=5434
docker compose up -d --wait
export DATABASE_URL="jdbc:postgresql://127.0.0.1:$FL_PG_PORT/fluxoledger"
export DATABASE_USER=app DATABASE_PASSWORD=local-dev
```

A porta do PostgreSQL fica presa a `127.0.0.1`. Escolha outro valor de `FL_PG_PORT` se `5434` estiver ocupada. As credenciais do exemplo são locais. Ao terminar, `docker compose down` encerra o banco e preserva o volume.

## Conciliar dois snapshots

Com `run_ledger` definido e o PostgreSQL conectado, gere o relatório com os arquivos sintéticos:

```bash
run_ledger reconcile --external examples/extrato.csv --internal examples/interno.json \
  --out target/conciliacao.json
run_id=$(jq -er '.runId' target/conciliacao.json)
run_ledger report --run "$run_id" --out target/recuperada.json
cmp target/conciliacao.json target/recuperada.json
```

O relatório esperado tem nove itens. Se repetir `reconcile` com os mesmos arquivos e sem `--previous`, a CLI reutiliza o mesmo `runId`. `report` recupera o JSON salvo sem precisar dos arquivos de entrada.

Para listar execuções disponíveis, use `run_ledger runs` (20 mais recentes) ou `run_ledger runs --limit 50` (1–100). A saída continua sendo um array JSON com somente `runId`, `createdAt` UTC, `previousRunId` e `ruleVersion`. Para buscar a página anterior, passe o UUID da última linha recebida: `run_ledger runs --limit 50 --before UUID`; a âncora não aparece na página seguinte. A ordenação usa `created_at DESC, id DESC`, então páginas não repetem nem perdem execuções quando timestamps empatam. Uma página sem resultados retorna `[]`. Use um UUID listado em `run_ledger report --run UUID --out arquivo.json`. O comando `runs` consulta `runs` em modo somente leitura, resolve âncora e página no mesmo snapshot e não cria nem migra schema. UUID malformado retorna `INVALID_INPUT`; UUID válido ausente retorna `RUN_NOT_FOUND`; falha de banco/schema retorna `RUNS_UNAVAILABLE`, sem detalhes internos.

### Comparar uma correção

Crie uma cópia do JSON do ERP com o valor do item `I2` corrigido. Use `--previous` para vincular a nova execução ao relatório original.

```bash
jq '(.lancamento[] | select(.id == "I2") | .value) = 20' \
  examples/interno.json > target/interno-corrigido.json
run_ledger reconcile --external examples/extrato.csv --internal target/interno-corrigido.json \
  --previous "$run_id" --out target/correcao.json
corrected_id=$(jq -er '.runId' target/correcao.json)
run_ledger compare --run "$corrected_id"
```

A resposta informa `previousNet`, `currentNet` e `delta` como strings decimais exatas por lado e moeda. Na amostra, o líquido BRL interno cai de `118,00` para `116,00`, diferença de `−2,00`. Uma combinação ausente em uma das execuções vale zero. Uma execução inexistente retorna `RUN_NOT_FOUND`; uma execução sem predecessora retorna `PREVIOUS_RUN_NOT_FOUND`.

Para adicionar um formato legado, implemente `ImportadorTransacoes` e registre o importador em [META-INF/services](src/main/resources/META-INF/services/app.ImportadorTransacoes).

## Exemplo legado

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

Para consultar o CSV de exemplo sem banco, digite `T1` quando a CLI pedir o ID:

```bash
env -u DATABASE_URL java -cp "target/classes:$(cat target/cp.txt)" \
  app.LeitorTransacoes src/test/resources/transacoes.csv
```

Com `DATABASE_URL` configurada, o mesmo modo legado persiste o arquivo por ID em `transactions`. A busca interativa continua usando a lista em memória do arquivo atual.

## Arquitetura

```mermaid
flowchart TB
    cli["CLI · LeitorTransacoes"]
    external["Extrato CSV e ERP JSON"] --> reader
    cli -->|"reconcile"| reader["LeitorLote · validação por linha"]
    reader --> reconcile["Conciliador · vínculos e divergências"]
    reconcile --> stores["BatchStore e ReconcileStore"]
    cli -->|"runs, report e compare"| queries["Consulta por execução"]
    cli -->|"Arquivo único"| legacy["ServiceLoader · importação legada"]
    legacy --> search["Busca em memória"]
    legacy -->|"Com DATABASE_URL"| store["TransactionStore"]
    stores -->|"Lotes, decisões e totais"| db[("PostgreSQL 17 · Docker Compose")]
    queries -->|"Histórico, relatórios e líquidos"| db
    store -->|"Atualização por ID"| db
```

| Componente | Responsabilidade |
| --- | --- |
| LeitorTransacoes | Roteamento da CLI para importação legada, `reconcile`, `runs`, `report` e `compare` |
| LeitorLote | Ler os dois lados, guardar posição e classificar linhas inválidas sem perder o lote |
| Conciliador | Associar por transacaoId explícito e depois por reference, data e tipo |
| BatchStore | Persistir os snapshots com digest e deduplicação por origem |
| ReconcileStore | Persistir decisões, membros, totais e JSON recuperável |
| RunCatalog e RunComparator | Listar execuções e comparar os líquidos por moeda em consultas de leitura |
| TransactionStore | Manter o armazenamento legado por ID separado |

## Modelagem de domínio e dados

Os registros imutáveis de Java separam uma transação de um lançamento de referência. A classe `Divergencia` calcula a diferença entre os valores quando ambos possuem a mesma moeda.

```mermaid
classDiagram
    direction LR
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
        +diferenca() BigDecimal
    }
    Identificavel <|.. Transacao
    Identificavel <|.. Lancamento
    Transacao --> TipoTransacao : tipo
    Divergencia --> Transacao : extrato
    Divergencia --> Lancamento : ERP
```

A tabela legada transactions mantém a semântica de atualização por ID, isolada do novo fluxo. Novas tabelas batches, batch_rows, runs, results, result_members e run_totals guardam cada lado e a decisão versionada.

```mermaid
erDiagram
    BATCHES ||--o{ BATCH_ROWS : contém
    BATCHES ||--o{ RUNS : extrato
    BATCHES ||--o{ RUNS : ERP
    RUNS o|--o{ RUNS : precede
    RUNS ||--o{ RESULTS : decide
    RUNS ||--o{ RUN_TOTALS : totaliza
    RESULTS ||--o{ RESULT_MEMBERS : inclui
    BATCH_ROWS ||--o{ RESULT_MEMBERS : referencia

    BATCHES {
        uuid id PK
        text source "EXTERNAL ou INTERNAL"
        char digest
        int parser_version
    }
    BATCH_ROWS {
        uuid batch_id PK, FK
        int position PK
        text status
    }
    RUNS {
        uuid id PK
        uuid external_batch FK
        uuid internal_batch FK
        uuid previous_run FK
        int rule_version
        jsonb report_json
    }
    RESULTS {
        uuid run_id PK, FK
        int ordinal PK
        text status
        text match_method
    }
    RESULT_MEMBERS {
        uuid run_id PK, FK
        uuid batch_id PK, FK
        int position PK, FK
        int ordinal FK
    }
    RUN_TOTALS {
        uuid run_id PK, FK
        text side PK
        char currency PK
        numeric net
    }
    TRANSACTIONS {
        text id PK
        text kind "SAQUE ou DEPOSITO"
        numeric amount
        char currency
    }
```

- `BigDecimal` preserva a precisão decimal, com validação da escala conforme a moeda e sem arredondamento automático
- Transações exigem ID, tipo, valor positivo e moeda válida
- O ID continua sendo a chave primária do armazenamento legado; IDs iguais em fontes novas permanecem em lotes distintos
- Digests SHA-256 e unicidade por fonte/parser/formato tornam a gravação idempotente
- Duplicata idêntica mantém uma linha canônica e evidencia extras; conteúdo conflitante sai do cálculo

Veja [LeitorLote](src/main/java/app/LeitorLote.java), [Conciliador](src/main/java/app/Conciliador.java), [BatchStore](src/main/java/app/BatchStore.java) e [ReconcileStore](src/main/java/app/ReconcileStore.java).

## Fluxo de importação

O modo reconcile lê os dois arquivos antes de abrir a transação. Lotes, decisões, membros e totais são gravados juntos; a escrita do relatório usa arquivo temporário e move atômico. Se a escrita do arquivo falhar depois do commit, report recupera o JSON armazenado pelo runId.

## Testes e integração contínua

Para testar a persistência e os comandos de consulta, aponte a suíte para um banco de teste separado. Os comandos abaixo assumem que o Compose está rodando no mesmo terminal.

```bash
test_db="fl_test_$(date +%s)_$$"
docker compose exec -T postgres createdb -U "$DATABASE_USER" "$test_db"
DATABASE_URL="jdbc:postgresql://127.0.0.1:$FL_PG_PORT/$test_db" mvn -B clean verify
```

Os testes sem banco cobrem importação, precisão decimal e regras de associação. Com PostgreSQL, a suíte cobre persistência, conciliação, paginação de `runs` e comparação por moeda.

O [GitHub Actions](https://github.com/PataroLucas/fluxoledger/actions) usa Java 17 e 21 e executa `mvn clean verify` com PostgreSQL descartável em pushes e pull requests. O fluxo exige os testes de persistência, conciliação, paginação e comparação e disponibiliza o JAR compilado como artefato. Para rodar a CLI a partir de classes ou do JAR, inclua as dependências Maven no classpath.

## Escopo do protótipo

Projeto educacional com arquivos sintéticos. Regras de associação têm versão explícita e preservam resultados anteriores. Sem vínculo seguro, não há associação por valor ou proximidade. Não são executadas operações financeiras reais.

O leitor JSON de conciliação na versão 2 preserva os decimais originais, rejeita chaves repetidas e conteúdo adicional após o documento. Um JSON importado pela versão 1 gera novo lote na primeira leitura pela versão 2. As leituras seguintes reutilizam o novo lote. Use `report --run` com o identificador antigo para recuperar a decisão anterior. O CSV permanece na versão 1.
