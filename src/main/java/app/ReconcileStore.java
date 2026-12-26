package app;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import java.util.LinkedHashMap;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Stores immutable run decisions and exact totals separately from the legacy transaction table. */
final class ReconcileStore implements AutoCloseable {
  record SavedRun(UUID id, boolean existing) {}
  private final Connection connection;
  private final boolean ownsConnection;
  private final ObjectMapper mapper = new ObjectMapper();

  ReconcileStore(String url, String user, String password) throws SQLException {
    connection = DriverManager.getConnection(url, user, password);
    ownsConnection = true;
  }

  ReconcileStore(Connection connection) { this.connection = connection; ownsConnection = false; }

  SavedRun save(UUID externalBatch, UUID internalBatch, UUID previous, RelatorioConciliacao report) throws SQLException {
    boolean ownsTransaction = connection.getAutoCommit();
    if (ownsTransaction) connection.setAutoCommit(false);
    try {
      if (previous != null) {
        try (var check = connection.prepareStatement("SELECT external_batch,internal_batch FROM runs WHERE id=?")) {
          check.setObject(1,previous);
          try (var rows = check.executeQuery()) {
            if (!rows.next()) throw new SQLException("Execução anterior inexistente");
            UUID oldExternal = rows.getObject(1,UUID.class), oldInternal = rows.getObject(2,UUID.class);
            boolean oneSideChanged = externalBatch.equals(oldExternal) ^ internalBatch.equals(oldInternal);
            if (!oneSideChanged) throw new SQLException("A correção precisa substituir exatamente um dos lotes anteriores");
          }
        }
      }
      UUID id;
      try (var insert = connection.prepareStatement("INSERT INTO runs(id,external_batch,internal_batch,rule_version,previous_run) VALUES (?,?,?,1,?) ON CONFLICT(external_batch,internal_batch,rule_version) DO NOTHING")) {
        id = UUID.randomUUID(); insert.setObject(1,id); insert.setObject(2,externalBatch); insert.setObject(3,internalBatch);
        if (previous == null) insert.setNull(4,java.sql.Types.OTHER); else insert.setObject(4,previous);
        boolean created = insert.executeUpdate() == 1;
        if (!created) {
          try (var find = connection.prepareStatement("SELECT id,previous_run FROM runs WHERE external_batch=? AND internal_batch=? AND rule_version=1")) {
            find.setObject(1,externalBatch); find.setObject(2,internalBatch);
            try (var rows = find.executeQuery()) {
              if (!rows.next()) throw new SQLException("Execução existente não encontrada");
              id = rows.getObject(1,UUID.class);
              UUID existingPrevious = rows.getObject(2,UUID.class);
              if (!java.util.Objects.equals(previous,existingPrevious)) throw new SQLException("Execução existente possui vínculo de correção diferente");
            }
          }
          if (ownsTransaction) connection.commit();
          return new SavedRun(id,true);
        }
      }
      storeItems(id, externalBatch, internalBatch, report);
      storeTotals(id, "EXTERNAL", report.externalTotals());
      storeTotals(id, "INTERNAL", report.internalTotals());
      storeExport(id, previous, externalBatch, internalBatch, report);
      if (ownsTransaction) connection.commit();
      return new SavedRun(id,false);
    } catch (SQLException | RuntimeException exception) { if (ownsTransaction) connection.rollback(); throw exception; }
    finally { if (ownsTransaction) connection.setAutoCommit(true); }
  }

  String export(UUID run) throws SQLException {
    try (var statement = connection.prepareStatement("SELECT report_json::text FROM runs WHERE id=?")) {
      statement.setObject(1,run);
      try (var rows = statement.executeQuery()) {
        if (!rows.next()) throw new SQLException("Execução inexistente");
        String json = rows.getString(1);
        if (json == null) throw new SQLException("Relatório não foi materializado");
        return json;
      }
    }
  }

  private void storeExport(UUID run, UUID previous, UUID external, UUID internal, RelatorioConciliacao report)
      throws SQLException {
    Map<String,Object> document = new LinkedHashMap<>();
    document.put("runId",run.toString()); document.put("previous",previous == null ? null : previous.toString());
    document.put("ruleVersion",1); document.put("externalBatch",batchMetadata(external)); document.put("internalBatch",batchMetadata(internal));
    document.put("items",report.items().stream().map(ReconcileStore::itemDocument).toList());
    document.put("externalTotals",totalsDocument(report.externalTotals())); document.put("internalTotals",totalsDocument(report.internalTotals()));
    try (var find = connection.prepareStatement("SELECT created_at FROM runs WHERE id=?")) {
      find.setObject(1,run);
      try (var rows = find.executeQuery()) {
        if (!rows.next()) throw new SQLException("Execução não encontrada para exportação");
        document.put("createdAt",rows.getTimestamp(1).toInstant().toString());
      }
    }
    try (var statement = connection.prepareStatement("UPDATE runs SET report_json=?::jsonb WHERE id=?")) {
      statement.setString(1,mapper.writeValueAsString(document)); statement.setObject(2,run); statement.executeUpdate();
    } catch (com.fasterxml.jackson.core.JsonProcessingException exception) { throw new SQLException("Não foi possível serializar relatório",exception); }
  }

  private Map<String,Object> batchMetadata(UUID id) throws SQLException {
    try (var statement = connection.prepareStatement("SELECT source,digest,parser_version,format,file_name,row_count FROM batches WHERE id=?")) {
      statement.setObject(1,id);
      try (var rows = statement.executeQuery()) {
        if (!rows.next()) throw new SQLException("Lote não encontrado");
        Map<String,Object> value = new LinkedHashMap<>(); value.put("batchId",id.toString()); value.put("source",rows.getString(1));
        value.put("sha256",rows.getString(2)); value.put("parserVersion",rows.getInt(3)); value.put("format",rows.getString(4));
        value.put("fileName",rows.getString(5)); value.put("rowCount",rows.getInt(6)); return value;
      }
    }
  }

  private static Map<String,Object> itemDocument(ResultadoConciliacao item) {
    Map<String,Object> value = new LinkedHashMap<>(); value.put("status",item.status().name());
    value.put("association",item.association()); value.put("reasons",item.reasons());
    value.put("delta",item.delta() == null ? null : item.delta().toPlainString());
    value.put("external",item.external().stream().map(ReconcileStore::rowDocument).toList());
    value.put("internal",item.internal().stream().map(ReconcileStore::rowDocument).toList()); return value;
  }
  private static Map<String,Object> rowDocument(RegistroConciliavel row) {
    Map<String,Object> value = new LinkedHashMap<>(); value.put("id",row.id()); value.put("position",row.position());
    value.put("type",row.type() == null ? null : row.type().name()); value.put("date",row.date() == null ? null : row.date().toString());
    value.put("value",row.value() == null ? null : row.value().toPlainString());
    value.put("currency",row.currency() == null ? null : row.currency().getCurrencyCode());
    value.put("reference",row.reference()); value.put("transacaoId",row.transacaoId()); value.put("invalidReason",row.invalidReason());
    return value;
  }
  private static Map<String,Object> totalsDocument(java.util.Map<String,TotalMoeda> totals) {
    Map<String,Object> values = new java.util.TreeMap<>();
    totals.forEach((currency,total) -> values.put(currency,Map.of("count",total.count(),"deposits",total.deposits().toPlainString(),
        "withdrawals",total.withdrawals().toPlainString(),"net",total.net().toPlainString())));
    return values;
  }

  private void storeItems(UUID run, UUID externalBatch, UUID internalBatch, RelatorioConciliacao report) throws SQLException {
    try (var result = connection.prepareStatement("INSERT INTO results(run_id,ordinal,status,match_method,reasons,delta) VALUES (?,?,?,?,?,?)");
         var member = connection.prepareStatement("INSERT INTO result_members(run_id,ordinal,batch_id,position,side) VALUES (?,?,?,?,?)")) {
      int ordinal = 0;
      for (ResultadoConciliacao item : report.items()) {
        ordinal++;
        result.setObject(1,run); result.setInt(2,ordinal); result.setString(3,item.status().name());
        result.setString(4,item.association()); result.setArray(5,connection.createArrayOf("text",item.reasons().toArray()));
        result.setBigDecimal(6,item.delta()); result.executeUpdate();
        for (RegistroConciliavel row : item.external()) addMember(member,run,ordinal,externalBatch,row,"EXTERNAL");
        for (RegistroConciliavel row : item.internal()) addMember(member,run,ordinal,internalBatch,row,"INTERNAL");
      }
    }
  }
  private static void addMember(java.sql.PreparedStatement statement, UUID run, int ordinal, UUID batch,
      RegistroConciliavel row, String side) throws SQLException {
    statement.setObject(1,run); statement.setInt(2,ordinal); statement.setString(5,side);
    statement.setObject(3,batch);
    statement.setInt(4,row.position()); statement.executeUpdate();
  }
  private void storeTotals(UUID run, String side, java.util.Map<String,TotalMoeda> totals) throws SQLException {
    try (var statement = connection.prepareStatement("INSERT INTO run_totals(run_id,side,currency,record_count,deposits,withdrawals,net) VALUES (?,?,?,?,?,?,?)")) {
      for (var item : totals.entrySet()) {
        statement.setObject(1,run); statement.setString(2,side); statement.setString(3,item.getKey());
        statement.setInt(4,item.getValue().count()); statement.setBigDecimal(5,item.getValue().deposits());
        statement.setBigDecimal(6,item.getValue().withdrawals()); statement.setBigDecimal(7,item.getValue().net()); statement.addBatch();
      }
      statement.executeBatch();
    }
  }
  @Override public void close() throws SQLException { if (ownsConnection) connection.close(); }
}
