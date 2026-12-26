package app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

/** Read-only comparison of a run's currency totals with its immediate predecessor. */
final class RunComparator implements AutoCloseable {
  record Total(String side, String currency, BigDecimal previousNet, BigDecimal currentNet, BigDecimal delta) {}
  record Comparison(UUID runId, UUID previousRunId, List<Total> totals) {}

  private final Connection connection;
  private final boolean ownsConnection;
  private final ObjectMapper mapper = new ObjectMapper();

  RunComparator(String url, String user, String password) throws SQLException {
    Connection opened=DriverManager.getConnection(url,user,password);
    try {
      opened.setReadOnly(true);
      opened.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
      opened.setAutoCommit(false);
    } catch (SQLException exception) {
      try { opened.close(); } catch (SQLException closeFailure) { exception.addSuppressed(closeFailure); }
      throw exception;
    }
    connection=opened;
    ownsConnection=true;
  }

  RunComparator(Connection connection) throws SQLException {
    this.connection=connection;
    connection.setReadOnly(true);
    connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
    connection.setAutoCommit(false);
    ownsConnection=false;
  }

  Comparison compare(UUID runId) throws SQLException {
    UUID previous;
    try (var statement=connection.prepareStatement("SELECT previous_run FROM runs WHERE id=?")) {
      statement.setObject(1,runId);
      try (var rows=statement.executeQuery()) {
        if (!rows.next()) throw new CompareRunNotFoundException();
        previous=rows.getObject("previous_run",UUID.class);
      }
    }
    if (previous==null) throw new RunHasNoPreviousException();

    record Key(String side,String currency) implements Comparable<Key> {
      @Override public int compareTo(Key other) {
        int sideOrder=side.compareTo(other.side);
        return sideOrder!=0 ? sideOrder : currency.compareTo(other.currency);
      }
    }
    Map<Key,BigDecimal> before=new LinkedHashMap<>(), after=new LinkedHashMap<>();
    String sql="SELECT run_id,side,currency,net FROM run_totals WHERE run_id IN (?,?) ORDER BY side,currency,run_id";
    try (var statement=connection.prepareStatement(sql)) {
      statement.setObject(1,previous);
      statement.setObject(2,runId);
      try (var rows=statement.executeQuery()) {
        while (rows.next()) {
          Key key=new Key(rows.getString("side"),rows.getString("currency").trim());
          (previous.equals(rows.getObject("run_id",UUID.class)) ? before : after).put(key,rows.getBigDecimal("net"));
        }
      }
    }
    TreeSet<Key> keys=new TreeSet<>();
    keys.addAll(before.keySet()); keys.addAll(after.keySet());
    List<Total> totals=new ArrayList<>();
    for (Key key:keys) {
      BigDecimal oldValue=before.getOrDefault(key,BigDecimal.ZERO);
      BigDecimal newValue=after.getOrDefault(key,BigDecimal.ZERO);
      totals.add(new Total(key.side(),key.currency(),oldValue,newValue,newValue.subtract(oldValue)));
    }
    return new Comparison(runId,previous,List.copyOf(totals));
  }

  String json(Comparison comparison) throws IOException {
    Map<String,Object> output=new LinkedHashMap<>();
    output.put("runId",comparison.runId().toString());
    output.put("previousRunId",comparison.previousRunId().toString());
    List<Map<String,Object>> totals=new ArrayList<>();
    for (Total total:comparison.totals()) {
      Map<String,Object> item=new LinkedHashMap<>();
      item.put("side",total.side()); item.put("currency",total.currency());
      item.put("previousNet",total.previousNet().toPlainString());
      item.put("currentNet",total.currentNet().toPlainString());
      item.put("delta",total.delta().toPlainString());
      totals.add(item);
    }
    output.put("totals",totals);
    return mapper.writeValueAsString(output);
  }

  @Override public void close() throws SQLException {
    try { connection.rollback(); } finally { if (ownsConnection) connection.close(); }
  }

  static final class CompareRunNotFoundException extends SQLException { CompareRunNotFoundException() { super("COMPARE_RUN_NOT_FOUND"); } }
  static final class RunHasNoPreviousException extends SQLException { RunHasNoPreviousException() { super("RUN_HAS_NO_PREVIOUS"); } }
}
