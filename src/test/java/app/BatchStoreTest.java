package app;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BatchStoreTest {
  private static String url() {
    String value = System.getenv("DATABASE_URL");
    if (value == null || value.isBlank()) throw new IllegalStateException("DATABASE_URL is required for BatchStoreTest");
    return value;
  }
  private static String user() { return System.getenv().getOrDefault("DATABASE_USER","app"); }
  private static String password() { return System.getenv().getOrDefault("DATABASE_PASSWORD","local-dev"); }

  @Test void persistsBothSourcesIdempotentlyAndKeepsDuplicateEvidence() throws Exception {
    String token = UUID.randomUUID().toString();
    Path external = Files.createTempFile("fl-external-", ".csv");
    Path internal = Files.createTempFile("fl-internal-", ".json");
    try {
      Files.writeString(external,"id,type,value,currency,date,reference\n"+token+"X1,DEPOSITO,10,BRL,2026-12-01,R1\n"+token+"X1,DEPOSITO,10.00,BRL,2026-12-01,R1\n"+token+"X2,DEPOSITO,1,BRL,2026-12-01,R2\n"+token+"X2,DEPOSITO,2,BRL,2026-12-01,R2\n");
      Files.writeString(internal,"{\"lancamento\":[{\"id\":\""+token+"X1\",\"transacaoId\":\""+token+"X1\",\"type\":\"DEPOSITO\",\"value\":10,\"currency\":\"BRL\",\"date\":\"2026-12-01\",\"reference\":\"R1\"}]}");
      var extRows = LeitorLote.ler(external,LadoLote.EXTERNAL);
      var intRows = LeitorLote.ler(internal,LadoLote.INTERNAL);
      String legacyId=token+"LEGACY";
      try (var legacy=new TransactionStore(url(),user(),password())) {
        legacy.save(List.of(new Transacao(legacyId,TipoTransacao.DEPOSITO,new java.math.BigDecimal("9.00"),java.util.Currency.getInstance("BRL"))));
      }
      BatchStore.SavedPair first, replay;
      try (var store = new BatchStore(url(),user(),password())) {
        first = store.savePair(external,extRows,internal,intRows);
        replay = store.savePair(external,extRows,internal,intRows);
      }
      assertFalse(first.externalWasExisting()); assertFalse(first.internalWasExisting());
      assertTrue(replay.externalWasExisting()); assertTrue(replay.internalWasExisting());
      assertEquals(first.externalBatch(),replay.externalBatch());
      try (var connection = DriverManager.getConnection(url(),user(),password());
           var statement = connection.prepareStatement("SELECT status,count(*) FROM batch_rows WHERE batch_id=? GROUP BY status ORDER BY status")) {
        statement.setObject(1,first.externalBatch());
        try (var rows = statement.executeQuery()) {
          var counts=new HashMap<String,Integer>(); while(rows.next()) counts.put(rows.getString(1),rows.getInt(2));
          assertEquals(1,counts.get("VALID")); assertEquals(1,counts.get("DUPLICATE")); assertEquals(2,counts.get("DUPLICATE_CONFLICT"));
        }
      }
      try (var legacy=new TransactionStore(url(),user(),password())) { assertTrue(legacy.find(legacyId).isPresent()); }
    } finally { Files.deleteIfExists(external); Files.deleteIfExists(internal); }
  }

  @Test void rollsBackBothSidesWhenSecondBatchInsertFails() throws Exception {
    String token=UUID.randomUUID().toString();
    Path external=Files.createTempFile("fl-rollback-external-", ".csv");
    Path internal=Files.createTempFile("fl-rollback-internal-", ".json");
    try {
      try (var migration=new BatchStore(url(),user(),password())) { /* ensure tables exist before installing the trigger */ }
      Files.writeString(external,"id,type,value,currency,date,reference\n"+token+"X,DEPOSITO,1,BRL,2026-12-01,R\n");
      Files.writeString(internal,"{\"lancamento\":[{\"id\":\""+token+"I\",\"type\":\"DEPOSITO\",\"value\":1,\"currency\":\"BRL\",\"date\":\"2026-12-01\"}]}");
      try (var connection=DriverManager.getConnection(url(),user(),password()); var statement=connection.createStatement()) {
        statement.execute("CREATE OR REPLACE FUNCTION fl_test_fail_internal() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF (SELECT source FROM batches WHERE id=NEW.batch_id)='INTERNAL' THEN RAISE EXCEPTION 'test rollback'; END IF; RETURN NEW; END $$");
        statement.execute("CREATE TRIGGER fl_test_fail_internal BEFORE INSERT ON batch_rows FOR EACH ROW EXECUTE FUNCTION fl_test_fail_internal()");
      }
      try (var store=new BatchStore(url(),user(),password())) {
        var ext=LeitorLote.ler(external,LadoLote.EXTERNAL); var in=LeitorLote.ler(internal,LadoLote.INTERNAL);
        assertThrows(java.sql.SQLException.class,()->store.savePair(external,ext,internal,in));
      } finally {
        try (var connection=DriverManager.getConnection(url(),user(),password()); var statement=connection.createStatement()) {
          statement.execute("DROP TRIGGER IF EXISTS fl_test_fail_internal ON batch_rows");
          statement.execute("DROP FUNCTION IF EXISTS fl_test_fail_internal()");
        }
      }
      try (var connection=DriverManager.getConnection(url(),user(),password());
           var statement=connection.prepareStatement("SELECT count(*) FROM batches WHERE digest=? AND source='EXTERNAL'")) {
        statement.setString(1,java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(external))));
        try (var rows=statement.executeQuery()) { assertTrue(rows.next()); assertEquals(0,rows.getInt(1)); }
      }
    } finally { Files.deleteIfExists(external); Files.deleteIfExists(internal); }
  }
}
