package app;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RunCatalogIntegrationTest {
  private java.sql.Connection connection() throws Exception {
    String url=System.getenv("DATABASE_URL");
    if (url==null || url.isBlank()) throw new IllegalStateException("DATABASE_URL is required for RunCatalogIntegrationTest");
    return DriverManager.getConnection(url,System.getenv().getOrDefault("DATABASE_USER","app"),System.getenv().getOrDefault("DATABASE_PASSWORD","local-dev"));
  }

  @Test void listsEmptyRunsWithoutMutation() throws Exception {
    try (var connection=connection(); var statement=connection.createStatement()) {
      statement.execute("CREATE TEMP TABLE runs(id UUID,created_at TIMESTAMPTZ,previous_run UUID,rule_version INTEGER)");
      try (var catalog=new RunCatalog(connection)) {
        assertTrue(connection.isReadOnly());
        assertEquals("[]",catalog.json(catalog.list(20)));
      }
    }
  }

  @Test void ordersTiesLimitsAndIncludesCorrectionLinkWithoutRawData() throws Exception {
    UUID earlier=UUID.fromString("00000000-0000-0000-0000-000000000001");
    UUID tiedLater=UUID.fromString("00000000-0000-0000-0000-000000000003");
    UUID tiedEarlier=UUID.fromString("00000000-0000-0000-0000-000000000002");
    try (var connection=connection(); var statement=connection.createStatement()) {
      statement.execute("CREATE TEMP TABLE runs(id UUID,created_at TIMESTAMPTZ,previous_run UUID,rule_version INTEGER)");
      try (var insert=connection.prepareStatement("INSERT INTO runs(id,created_at,previous_run,rule_version) VALUES (?,?::timestamptz,?,?)")) {
        insert.setObject(1,earlier); insert.setString(2,"2026-01-01T00:00:00Z"); insert.setNull(3,java.sql.Types.OTHER); insert.setInt(4,1); insert.executeUpdate();
        insert.setObject(1,tiedEarlier); insert.setString(2,"2026-02-01T00:00:00Z"); insert.setNull(3,java.sql.Types.OTHER); insert.setInt(4,1); insert.executeUpdate();
        insert.setObject(1,tiedLater); insert.setString(2,"2026-02-01T00:00:00Z"); insert.setObject(3,tiedEarlier); insert.setInt(4,2); insert.executeUpdate();
      }
      try (var catalog=new RunCatalog(connection)) {
        var rows=catalog.list(2);
        assertEquals(2,rows.size());
        assertEquals(tiedLater,rows.get(0).id());
        assertEquals(tiedEarlier,rows.get(1).id());
        assertEquals(tiedEarlier,rows.get(0).previousRunId());
        String json=catalog.json(rows);
        assertTrue(json.contains("\"runId\":\""+tiedLater+"\""));
        assertTrue(json.contains("\"previousRunId\":\""+tiedEarlier+"\""));
        assertTrue(json.contains("\"createdAt\":\"2026-02-01T00:00:00Z\""));
        assertFalse(json.contains("report_json"));
        assertFalse(json.contains("raw"));

        assertEquals(tiedLater,catalog.list(1).get(0).id());
        var secondPage=catalog.list(1,tiedLater);
        assertEquals(1,secondPage.size());
        assertEquals(tiedEarlier,secondPage.get(0).id());
        assertEquals(earlier,catalog.list(1,tiedEarlier).get(0).id());
        assertTrue(catalog.list(1,earlier).isEmpty());
        assertEquals("[]",catalog.json(catalog.list(1,earlier)));
        assertThrows(RunCatalog.RunNotFoundException.class,
            () -> catalog.list(1,UUID.fromString("00000000-0000-0000-0000-000000000099")));
      }
      try (var count=statement.executeQuery("SELECT count(*) FROM runs")) {
        assertTrue(count.next());
        assertEquals(3,count.getInt(1));
      }
    }
  }
}
