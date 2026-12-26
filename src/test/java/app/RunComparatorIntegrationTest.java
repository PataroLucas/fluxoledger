package app;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RunComparatorIntegrationTest {
  private java.sql.Connection connection() throws Exception {
    String url=System.getenv("DATABASE_URL");
    if (url==null || url.isBlank()) throw new IllegalStateException("DATABASE_URL is required for RunComparatorIntegrationTest");
    return DriverManager.getConnection(url,System.getenv().getOrDefault("DATABASE_USER","app"),System.getenv().getOrDefault("DATABASE_PASSWORD","local-dev"));
  }

  @Test void comparesExactNetsAndTreatsMissingCurrencyAsZero() throws Exception {
    UUID previous=UUID.fromString("10000000-0000-0000-0000-000000000001");
    UUID current=UUID.fromString("10000000-0000-0000-0000-000000000002");
    try (var connection=connection(); var statement=connection.createStatement()) {
      statement.execute("CREATE TEMP TABLE runs(id UUID PRIMARY KEY,previous_run UUID)");
      statement.execute("CREATE TEMP TABLE run_totals(run_id UUID,side TEXT,currency CHAR(3),net NUMERIC(36,18))");
      try (var insert=connection.prepareStatement("INSERT INTO runs VALUES (?,?)")) {
        insert.setObject(1,previous); insert.setNull(2,java.sql.Types.OTHER); insert.executeUpdate();
        insert.setObject(1,current); insert.setObject(2,previous); insert.executeUpdate();
      }
      try (var insert=connection.prepareStatement("INSERT INTO run_totals VALUES (?,?,?,?)")) {
        insert.setObject(1,previous); insert.setString(2,"EXTERNAL"); insert.setString(3,"BRL"); insert.setBigDecimal(4,new java.math.BigDecimal("118.000000000000000001")); insert.executeUpdate();
        insert.setObject(1,current); insert.setString(2,"EXTERNAL"); insert.setString(3,"BRL"); insert.setBigDecimal(4,new java.math.BigDecimal("116.000000000000000000")); insert.executeUpdate();
        insert.setObject(1,current); insert.setString(2,"INTERNAL"); insert.setString(3,"USD"); insert.setBigDecimal(4,new java.math.BigDecimal("0.000000000000000007")); insert.executeUpdate();
      }
      try (var comparator=new RunComparator(connection)) {
        var result=comparator.compare(current);
        var brl=result.totals().stream().filter(item->item.side().equals("EXTERNAL") && item.currency().equals("BRL")).findFirst().orElseThrow();
        assertEquals("118.000000000000000001",brl.previousNet().toPlainString());
        assertEquals("116.000000000000000000",brl.currentNet().toPlainString());
        assertEquals("-2.000000000000000001",brl.delta().toPlainString());
        var usd=result.totals().stream().filter(item->item.side().equals("INTERNAL") && item.currency().equals("USD")).findFirst().orElseThrow();
        assertEquals("0",usd.previousNet().toPlainString());
        assertEquals("0.000000000000000007",usd.currentNet().toPlainString());
        assertEquals("0.000000000000000007",usd.delta().toPlainString());
        String json=comparator.json(result);
        assertTrue(json.contains("\"previousNet\":\"118.000000000000000001\""));
        assertTrue(json.contains("\"delta\":\"-2.000000000000000001\""));
      }
    }
  }

  @Test void distinguishesMissingRunFromRunWithoutPrevious() throws Exception {
    UUID root=UUID.fromString("20000000-0000-0000-0000-000000000001");
    try (var connection=connection(); var statement=connection.createStatement()) {
      statement.execute("CREATE TEMP TABLE runs(id UUID PRIMARY KEY,previous_run UUID)");
      statement.execute("CREATE TEMP TABLE run_totals(run_id UUID,side TEXT,currency CHAR(3),net NUMERIC(36,18))");
      try (var insert=connection.prepareStatement("INSERT INTO runs VALUES (?,NULL)")) { insert.setObject(1,root); insert.executeUpdate(); }
      try (var comparator=new RunComparator(connection)) {
        assertThrows(RunComparator.CompareRunNotFoundException.class,()->comparator.compare(UUID.randomUUID()));
        assertThrows(RunComparator.RunHasNoPreviousException.class,()->comparator.compare(root));
      }
    }
  }
}
