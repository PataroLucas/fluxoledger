package app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Read-only index of persisted reconciliation runs. This class never initializes schema. */
final class RunCatalog implements AutoCloseable {
  record Run(UUID id, Instant createdAt, UUID previousRunId, int ruleVersion) {}

  private final Connection connection;
  private final boolean ownsConnection;
  private final ObjectMapper mapper = new ObjectMapper();

  RunCatalog(String url, String user, String password) throws SQLException {
    Connection opened = DriverManager.getConnection(url, user, password);
    try {
      opened.setReadOnly(true);
      opened.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
      opened.setAutoCommit(false);
    } catch (SQLException exception) {
      try { opened.close(); }
      catch (SQLException closeFailure) { exception.addSuppressed(closeFailure); }
      throw exception;
    }
    connection = opened;
    ownsConnection = true;
  }

  RunCatalog(Connection connection) throws SQLException {
    this.connection = connection;
    connection.setReadOnly(true);
    connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
    connection.setAutoCommit(false);
    ownsConnection = false;
  }

  List<Run> list(int limit) throws SQLException {
    return list(limit,null);
  }

  List<Run> list(int limit, UUID before) throws SQLException {
    if (limit < 1 || limit > 100) throw new IllegalArgumentException("limit deve estar entre 1 e 100");
    List<Run> runs = new ArrayList<>();
    OffsetDateTime anchorTime=null;
    if (before!=null) {
      try (var anchor=connection.prepareStatement("SELECT created_at FROM runs WHERE id=?")) {
        anchor.setObject(1,before);
        try (var rows=anchor.executeQuery()) {
          if (!rows.next()) throw new RunNotFoundException();
          anchorTime=rows.getObject("created_at",OffsetDateTime.class);
        }
      }
    }
    String sql=before==null
        ? "SELECT id,created_at,previous_run,rule_version FROM runs ORDER BY created_at DESC,id DESC LIMIT ?"
        : "SELECT id,created_at,previous_run,rule_version FROM runs WHERE (created_at,id) < (?,?) ORDER BY created_at DESC,id DESC LIMIT ?";
    try (var statement = connection.prepareStatement(sql)) {
      int limitIndex=1;
      if (before!=null) {
        statement.setObject(1,anchorTime);
        statement.setObject(2,before);
        limitIndex=3;
      }
      statement.setInt(limitIndex, limit);
      try (var rows = statement.executeQuery()) {
        while (rows.next()) {
          OffsetDateTime created = rows.getObject("created_at", OffsetDateTime.class);
          runs.add(new Run(rows.getObject("id", UUID.class), created.toInstant(),
              rows.getObject("previous_run", UUID.class), rows.getInt("rule_version")));
        }
      }
    }
    return List.copyOf(runs);
  }

  String json(List<Run> runs) throws IOException {
    List<Map<String,Object>> output = new ArrayList<>(runs.size());
    for (Run run : runs) {
      Map<String,Object> item = new LinkedHashMap<>();
      item.put("runId", run.id().toString());
      item.put("createdAt", DateTimeFormatter.ISO_INSTANT.format(run.createdAt()));
      item.put("previousRunId", run.previousRunId() == null ? null : run.previousRunId().toString());
      item.put("ruleVersion", run.ruleVersion());
      output.add(item);
    }
    return mapper.writeValueAsString(output);
  }

  @Override public void close() throws SQLException {
    try { connection.rollback(); }
    finally { if (ownsConnection) connection.close(); }
  }

  static final class RunNotFoundException extends SQLException {
    RunNotFoundException() { super("RUN_NOT_FOUND"); }
  }
}
