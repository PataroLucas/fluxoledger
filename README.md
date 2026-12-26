# FluxoLedger — Motor de processamento financeiro

[![Java CI](https://github.com/PataroLucas/fluxoledger/actions/workflows/ci.yml/badge.svg)](https://github.com/PataroLucas/fluxoledger/actions/workflows/ci.yml)

CLI Java 17 para importar transações e conciliar snapshots independentes de extrato e ERP, preservar decisões por lote e exportar relatório reproduzível.

**Java 17 · Jackson · ServiceLoader · JDBC · PostgreSQL · Docker Compose · JUnit 5 · Maven**

## Como funciona

O comando legado de um arquivo continua disponível. O novo subcomando reconcile valida cada linha dos dois lados, concilia por vínculo explícito ou chave de referência e persiste lotes, decisões e totais isolados do armazenamento legado.

![Fluxo visual de importação e persistência de transações financeiras](docs/importacao.svg)

As entradas de demonstração são sintéticas: [extrato CSV](examples/extrato.csv) e [ERP JSON](examples/interno.json). Estrutura inválida aborta; linha legível com campo inválido permanece como INVALID no relatório.

## Arquitetura

```mermaid
flowchart TB
    file["Arquivo CSV ou JSON"] --> cli["LeitorTransacoes · CLI"]
    subgraph java["Aplicação Java"]
        direction TB
        cli --> loader["ServiceLoader · comando legado"]
        cli -->|"reconcile"| reader["LeitorLote · valida cada linha"]
        loader -->|"CSV/JSON legado"| legacy["TransactionStore"]
        reader --> domain["Conciliador determinístico"]
        domain --> batches["BatchStore · lotes e linhas"]
        domain --> results["ReconcileStore · runs, itens e totais"]
    end
    subgraph compose["Docker Compose"]
        db[("PostgreSQL 17")]
        data[("Volume persistente")]
        db --- data
    end
    legacy -->|"UPSERT legado por ID"| db
    batches --> db
    results --> db
    domain -.->|"Dados inválidos"| invalid["Interromper importação"]
    store -.->|"Falha SQL"| rollback["ROLLBACK"]
```

| Componente | Responsabilidade |
| --- | --- |
| LeitorTransacoes | Preservar o modo legado e oferecer reconcile/report |
| LeitorLote | Ler os dois lados, guardar posição e classificar linhas inválidas sem perder o lote |
| Conciliador | Associar por transacaoId explícito e depois por reference, data e tipo |
| BatchStore | Persistir os snapshots com digest e deduplicação por origem |
| ReconcileStore | Persistir decisões, membros, totais e JSON recuperável |
| TransactionStore | Manter o armazenamento legado por ID separado |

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

A tabela legada transactions mantém a semântica de atualização por ID, isolada do novo fluxo. Novas tabelas batches, batch_rows, runs, results, result_members e run_totals guardam cada lado e a decisão versionada.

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
- O ID continua sendo a chave primária do armazenamento legado; IDs iguais em fontes novas permanecem em lotes distintos
- Digests SHA-256 e unicidade por fonte/parser/formato tornam a gravação idempotente
- Duplicata idêntica mantém uma linha canônica e evidencia extras; conteúdo conflitante sai do cálculo

Veja [LeitorLote](src/main/java/app/LeitorLote.java), [Conciliador](src/main/java/app/Conciliador.java), [BatchStore](src/main/java/app/BatchStore.java) e [ReconcileStore](src/main/java/app/ReconcileStore.java).

## Fluxo de importação

O modo reconcile lê os dois arquivos antes de abrir a transação. Lotes, decisões, membros e totais são gravados juntos; a escrita do relatório usa arquivo temporário e move atômico. Se a escrita do arquivo falhar depois do commit, report recupera o JSON armazenado pelo runId.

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

O PostgreSQL usa volume persistente e porta padrão 5434, parametrizável com FL_PG_PORT. O comando legado pode rodar sem banco; reconcile exige DATABASE_URL.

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

Após a importação com PostgreSQL, a saída informa que duas transações foram persistidas. Digite `T1` no terminal para consultar o registro importado. A busca interativa usa a lista em memória do arquivo atual.

## Conciliar dois snapshots

Com PostgreSQL disponível, execute `mvn compile dependency:build-classpath -Dmdep.outputFile=target/cp.txt` e defina no shell `run_ledger() { java -cp "target/classes:$(cat target/cp.txt)" app.LeitorTransacoes "$@"; }`. Rode `run_ledger reconcile --external examples/extrato.csv --internal examples/interno.json --out target/conciliacao.json`. Depois obtenha runId com `jq -r .runId target/conciliacao.json`, repita a conciliação para outro arquivo e compare com `cmp`; recupere com `run_ledger report --run "$run_id" --out target/recuperada.json`.

Para listar execuções disponíveis, use `run_ledger runs` (20 mais recentes) ou `run_ledger runs --limit 50` (1–100). A saída continua sendo um array JSON com somente `runId`, `createdAt` UTC, `previousRunId` e `ruleVersion`. Para buscar a página anterior, passe o UUID da última linha recebida: `run_ledger runs --limit 50 --before UUID`; a âncora não aparece na página seguinte. A ordenação usa `created_at DESC, id DESC`, então páginas não repetem nem perdem execuções quando timestamps empatam. Uma página sem resultados retorna `[]`. Use um UUID listado em `run_ledger report --run UUID --out arquivo.json`. O comando `runs` consulta `runs` em modo somente leitura, resolve âncora e página no mesmo snapshot e não cria nem migra schema. UUID malformado retorna `INVALID_INPUT`; UUID válido ausente retorna `RUN_NOT_FOUND`; falha de banco/schema retorna `RUNS_UNAVAILABLE`, sem detalhes internos.

O caso sintético cobre vínculo explícito, diferenças de valor/moeda, ausências, ambiguidade, duplicata idêntica e linha inválida. O relatório esperado contém nove itens. O mesmo par reutiliza o run; uma correção de um arquivo passa `--previous RUN_UUID`.

Para comparar uma correção com o run indicado em `previous_run`, execute `run_ledger compare --run UUID`. A resposta informa `previousNet`, `currentNet` e `delta` como strings decimais exatas, por lado e moeda; uma combinação ausente em um dos runs vale zero. O comando é somente leitura e usa um snapshot consistente. Um run inexistente retorna `RUN_NOT_FOUND`; um run sem predecessor retorna `PREVIOUS_RUN_NOT_FOUND`.

Para adicionar um formato legado, implemente `ImportadorTransacoes` e registre o importador em [META-INF/services](src/main/resources/META-INF/services/app.ImportadorTransacoes).

## Testes e integração contínua

Os testes puros cobrem importadores legados, validação nova e associação. BatchStoreTest e ReconcileIntegrationTest exercitam a persistência PostgreSQL; o ambiente precisa fornecer DATABASE_URL e não pode pular esses testes.

O [GitHub Actions](https://github.com/PataroLucas/fluxoledger/actions) usa Java 17 e 21 e executa `mvn clean verify` com PostgreSQL descartável em pushes e pull requests. O fluxo exige os testes de persistência, conciliação, paginação e comparação e disponibiliza o JAR compilado como artefato. Para rodar a CLI a partir de classes ou do JAR, inclua as dependências Maven no classpath.

## Escopo do protótipo

Projeto educacional com arquivos sintéticos. Regras de associação têm versão explícita e preservam resultados anteriores. Sem vínculo seguro, não há associação por valor ou proximidade. Não são executadas operações financeiras reais.

O leitor JSON de conciliação na versão 2 preserva os decimais originais, rejeita chaves repetidas e conteúdo adicional após o documento. Um JSON importado pela versão 1 gera novo lote na primeira leitura pela versão 2. As leituras seguintes reutilizam o novo lote. Use `report --run` com o identificador antigo para recuperar a decisão anterior. O CSV permanece na versão 1.
