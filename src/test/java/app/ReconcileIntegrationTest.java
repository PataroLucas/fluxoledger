package app;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ReconcileIntegrationTest {
  @Test void persistsOneRunAndAllowsExactReportRecovery() throws Exception {
    String url=System.getenv("DATABASE_URL");
    if (url==null || url.isBlank()) throw new IllegalStateException("DATABASE_URL is required for ReconcileIntegrationTest");
    String user=System.getenv().getOrDefault("DATABASE_USER","app"), password=System.getenv().getOrDefault("DATABASE_PASSWORD","local-dev");
    Path external=Files.createTempFile("fl-accept-external-", ".csv");
    Path internal=Files.createTempFile("fl-accept-internal-", ".json");
    String nonce=UUID.randomUUID().toString().replace("-","");
    StringBuilder csvWhitespace=new StringBuilder(), jsonWhitespace=new StringBuilder();
    for (char digit:nonce.toCharArray()) {
      int count=Character.digit(digit,16)+1;
      csvWhitespace.append("\n".repeat(count));
      jsonWhitespace.append(" ".repeat(count)).append('\n');
    }
    Files.writeString(external,Files.readString(Path.of("examples/extrato.csv"))+csvWhitespace);
    Files.writeString(internal,Files.readString(Path.of("examples/interno.json"))+jsonWhitespace);
    try {
    var ext=LeitorLote.ler(external,LadoLote.EXTERNAL); var in=LeitorLote.ler(internal,LadoLote.INTERNAL);
    var report=new Conciliador().conciliar(ext.stream().map(row->row.valida()
        ? RegistroConciliavel.valid(row.id(),row.posicao(),row.type(),row.date(),row.valor(),row.currency(),row.reference(),null)
        : RegistroConciliavel.invalid(row.id(),row.posicao(),row.erro())).toList(),
        in.stream().map(row->row.valida()
        ? RegistroConciliavel.valid(row.id(),row.posicao(),row.type(),row.date(),row.valor(),row.currency(),row.reference(),row.transacaoId())
        : RegistroConciliavel.invalid(row.id(),row.posicao(),row.erro())).toList());
    ReconcileStore.SavedRun first, replay;
    try (var batches=new BatchStore(url,user,password)) {
      var pair=batches.savePair(external,ext,internal,in);
      var barrier=new CyclicBarrier(2); var pool=Executors.newFixedThreadPool(2);
      try {
        var a=pool.submit(()->{ barrier.await(); try(var runs=new ReconcileStore(url,user,password)) { return runs.save(pair.externalBatch(),pair.internalBatch(),null,report); } });
        var b=pool.submit(()->{ barrier.await(); try(var runs=new ReconcileStore(url,user,password)) { return runs.save(pair.externalBatch(),pair.internalBatch(),null,report); } });
        first=a.get(10,TimeUnit.SECONDS); replay=b.get(10,TimeUnit.SECONDS);
      } finally { pool.shutdownNow(); }
      try (var runs=new ReconcileStore(url,user,password)) {
        String exported=runs.export(first.id());
        assertTrue(exported.contains("\"runId\""));
        assertTrue(exported.contains(first.id().toString()));
        assertEquals(9,report.items().size());
        assertEquals(new BigDecimal("100.00"),report.externalTotals().get("BRL").net());
        assertEquals(new BigDecimal("118.00"),report.internalTotals().get("BRL").net());
      }
    }
    assertEquals(first.id(),replay.id());
    assertNotEquals(first.existing(),replay.existing());
    try (var runs=new ReconcileStore(url,user,password)) {
      String createdAt=new com.fasterxml.jackson.databind.ObjectMapper().readTree(runs.export(first.id())).path("createdAt").asText();
      assertDoesNotThrow(()->Instant.parse(createdAt));
    }
    try (var runs=new ReconcileStore(url,user,password)) {
      assertThrows(java.sql.SQLException.class,()->runs.save(
          UUID.fromString("00000000-0000-0000-0000-000000000001"),
          UUID.fromString("00000000-0000-0000-0000-000000000002"),first.id(),report));
    }

    Path corrected=Files.createTempFile("fl-corrected-", ".json");
    try {
      Files.writeString(corrected,Files.readString(internal).replace("\"value\":18","\"value\":20"));
      var correctedRows=LeitorLote.ler(corrected,LadoLote.INTERNAL);
      var correctedReport=new Conciliador().conciliar(ext.stream().map(row->row.valida()
          ? RegistroConciliavel.valid(row.id(),row.posicao(),row.type(),row.date(),row.valor(),row.currency(),row.reference(),null)
          : RegistroConciliavel.invalid(row.id(),row.posicao(),row.erro())).toList(),
          correctedRows.stream().map(row->row.valida()
          ? RegistroConciliavel.valid(row.id(),row.posicao(),row.type(),row.date(),row.valor(),row.currency(),row.reference(),row.transacaoId())
          : RegistroConciliavel.invalid(row.id(),row.posicao(),row.erro())).toList());
      try (var batches=new BatchStore(url,user,password)) {
        var changed=batches.savePair(external,ext,corrected,correctedRows);
        String trigger="fl_fail_result_"+UUID.randomUUID().toString().replace("-","");
        try (var connection=java.sql.DriverManager.getConnection(url,user,password); var statement=connection.createStatement()) {
          statement.execute("CREATE FUNCTION "+trigger+"() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'forced result failure'; END $$");
          statement.execute("CREATE TRIGGER "+trigger+" BEFORE INSERT ON results FOR EACH ROW EXECUTE FUNCTION "+trigger+"()");
        }
        try (var runs=new ReconcileStore(url,user,password)) {
          assertThrows(java.sql.SQLException.class,()->runs.save(changed.externalBatch(),changed.internalBatch(),first.id(),correctedReport));
        } finally {
          try (var connection=java.sql.DriverManager.getConnection(url,user,password); var statement=connection.createStatement()) {
            statement.execute("DROP TRIGGER IF EXISTS "+trigger+" ON results");
            statement.execute("DROP FUNCTION IF EXISTS "+trigger+"()");
          }
        }
        try (var runs=new ReconcileStore(url,user,password)) {
          var correction=runs.save(changed.externalBatch(),changed.internalBatch(),first.id(),correctedReport);
          assertNotEquals(first.id(),correction.id());
          assertTrue(runs.export(correction.id()).contains(first.id().toString()));
        }
      }
    } finally { Files.deleteIfExists(corrected); }
    } finally { Files.deleteIfExists(external); Files.deleteIfExists(internal); }
  }
}
