# FluxoLedger

Motor educacional de importação e conciliação financeira em Java 17.
Importa CSV e JSON via ServiceLoader e Jackson, valida transações e moedas com BigDecimal,
modela lançamentos e diferenças e permite consultar transações por ID.
A persistência PostgreSQL usa JDBC, batch e transação com rollback; sem DATABASE_URL o leitor opera em memória.

## Executar

```bash
docker compose up -d --wait
export DATABASE_URL=jdbc:postgresql://localhost:5434/fluxoledger
export DATABASE_USER=app DATABASE_PASSWORD=local-dev
mvn test
mvn compile dependency:build-classpath -Dmdep.outputFile=classpath.txt
java -cp "target/classes:$(cat classpath.txt)" app.LeitorTransacoes src/test/resources/transacoes.csv
```

A suíte cobre formatos, dados inválidos, precisão e regras monetárias. O teste de integração PostgreSQL é executado quando DATABASE_URL está definido.
O CSV usa cabeçalho id,type,value,currency; o JSON contém uma lista na propriedade transacao.
Para adicionar outro formato, implemente ImportadorTransacoes e registre a classe em META-INF/services/app.ImportadorTransacoes.
Dados de demonstração são sintéticos. Não utilizar para operações financeiras reais.
