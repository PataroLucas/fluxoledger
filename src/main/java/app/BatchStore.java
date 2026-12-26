package app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Immutable, source-scoped persistence for the new reconciliation flow. */
final class BatchStore implements AutoCloseable {
  record SavedPair(UUID externalBatch, UUID internalBatch, boolean externalWasExisting, boolean internalWasExisting) {}
  private final Connection connection;

  BatchStore(String url, String user, String password) throws SQLException {
    connection = DriverManager.getConnection(url, user, password);
    migrate();
  }

  SavedPair savePair(Path externalFile, List<LinhaLote> external, Path internalFile, List<LinhaLote> internal)
      throws SQLException, IOException {
    boolean ownsTransaction = connection.getAutoCommit();
    if (ownsTransaction) connection.setAutoCommit(false);
    try {
      SavedBatch ext = save(LadoLote.EXTERNAL, externalFile, external);
      SavedBatch in = save(LadoLote.INTERNAL, internalFile, internal);
      if (ownsTransaction) connection.commit();
      return new SavedPair(ext.id(), in.id(), ext.existing(), in.existing());
    } catch (SQLException | IOException | RuntimeException exception) {
      if (ownsTransaction) connection.rollback();
      throw exception;
    } finally { if (ownsTransaction) connection.setAutoCommit(true); }
  }

  void beginTransaction() throws SQLException { if (!connection.getAutoCommit()) throw new SQLException("Transação já iniciada"); connection.setAutoCommit(false); }
  void commitTransaction() throws SQLException { connection.commit(); connection.setAutoCommit(true); }
  void rollbackTransaction() throws SQLException { connection.rollback(); connection.setAutoCommit(true); }
  Connection connection() { return connection; }

  private record SavedBatch(UUID id, boolean existing) {}
  private SavedBatch save(LadoLote side, Path file, List<LinhaLote> rows) throws SQLException, IOException {
    byte[] bytes = Files.readAllBytes(file);
    String format = file.getFileName().toString().toLowerCase().endsWith(".csv") ? "CSV" : "JSON";
    // Keep old JSON results replayable without reusing rows parsed via floating point.
    int parserVersion = format.equals("JSON") ? 2 : 1;
    String digest = sha256(bytes);
    UUID id = UUID.randomUUID();
    try (var statement = connection.prepareStatement("INSERT INTO batches(id,source,digest,parser_version,format,file_name,row_count) VALUES (?,?,?,?,?,?,?) ON CONFLICT(source,digest,parser_version,format) DO NOTHING")) {
      statement.setObject(1, id); statement.setString(2, side.name()); statement.setString(3, digest);
      statement.setInt(4, parserVersion); statement.setString(5, format); statement.setString(6, file.getFileName().toString());
      statement.setInt(7, rows.size());
      boolean created = statement.executeUpdate() == 1;
      if (!created) {
        try (var query = connection.prepareStatement("SELECT id FROM batches WHERE source=? AND digest=? AND parser_version=? AND format=?")) {
          query.setString(1, side.name()); query.setString(2, digest); query.setInt(3, parserVersion); query.setString(4, format);
          try (var result = query.executeQuery()) { if (!result.next()) throw new SQLException("Lote existente não foi localizado"); return new SavedBatch(result.getObject(1, UUID.class), true); }
        }
      }
    }
    writeRows(id, rows);
    return new SavedBatch(id, false);
  }

  private void writeRows(UUID batch, List<LinhaLote> rows) throws SQLException {
    Map<String, List<LinhaLote>> groups = new LinkedHashMap<>();
    for (LinhaLote row : rows) if (row.valida()) groups.computeIfAbsent(row.id(), ignored -> new ArrayList<>()).add(row);
    Map<Integer, String> statuses = new LinkedHashMap<>();
    Map<Integer, Integer> duplicateOf = new LinkedHashMap<>();
    for (List<LinhaLote> group : groups.values()) {
      if (group.size() == 1) { statuses.put(group.get(0).posicao(), "VALID"); continue; }
      boolean identical = group.stream().map(BatchStore::canonicalRow).distinct().count() == 1;
      for (int index = 0; index < group.size(); index++) {
        LinhaLote row = group.get(index);
        if (identical && index > 0) { statuses.put(row.posicao(), "DUPLICATE"); duplicateOf.put(row.posicao(), group.get(0).posicao()); }
        else if (!identical) statuses.put(row.posicao(), "DUPLICATE_CONFLICT");
        else statuses.put(row.posicao(), "VALID");
      }
    }
    String sql = "INSERT INTO batch_rows(batch_id,position,external_id,transaction_id,reference,transaction_date,transaction_type,currency,amount,valid,status,error_code,duplicate_of,row_hash) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
    try (var statement = connection.prepareStatement(sql)) {
      for (LinhaLote row : rows) {
        String status = row.valida() ? statuses.getOrDefault(row.posicao(), "VALID") : "INVALID";
        statement.setObject(1, batch); statement.setInt(2, row.posicao()); statement.setString(3, row.id());
        statement.setString(4, row.transacaoId()); statement.setString(5, row.reference());
        statement.setObject(6, row.date()); statement.setString(7, row.type() == null ? null : row.type().name());
        statement.setString(8, row.currency() == null ? null : row.currency().getCurrencyCode()); statement.setBigDecimal(9, row.valor());
        statement.setBoolean(10, row.valida()); statement.setString(11, status); statement.setString(12, row.erro());
        if (duplicateOf.containsKey(row.posicao())) statement.setInt(13, duplicateOf.get(row.posicao())); else statement.setNull(13, java.sql.Types.INTEGER);
        statement.setString(14, sha256(canonicalRow(row).getBytes(StandardCharsets.UTF_8))); statement.addBatch();
      }
      statement.executeBatch();
    }
  }

  private static String canonicalRow(LinhaLote row) { return row.id()+"|"+row.transacaoId()+"|"+row.reference()+"|"+row.date()+"|"+row.type()+"|"+row.valor()+"|"+row.currency(); }
  private static String sha256(byte[] bytes) {
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    catch (NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
  }

  private void migrate() throws SQLException {
    connection.setAutoCommit(false);
    try {
      try (Statement statement = connection.createStatement()) {
        statement.execute("CREATE TABLE IF NOT EXISTS ledger_schema_migrations(version INTEGER PRIMARY KEY, installed_at TIMESTAMPTZ NOT NULL DEFAULT now())");
        boolean installed;
        try (var result = statement.executeQuery("SELECT 1 FROM ledger_schema_migrations WHERE version=1")) {
          installed = result.next();
        }
        if (!installed) {
          String migration;
          try (var input = BatchStore.class.getResourceAsStream("/db/migration/V1__batches.sql")) {
            if (input == null) throw new SQLException("Migração V1 ausente");
            migration = new String(input.readAllBytes(), StandardCharsets.UTF_8);
          } catch (IOException exception) { throw new SQLException("Não foi possível ler V1", exception); }
          for (String command : migration.split(";")) if (!command.isBlank()) statement.execute(command);
          statement.executeUpdate("INSERT INTO ledger_schema_migrations(version) VALUES (1)");
        }
      }
      connection.commit();
    } catch (SQLException exception) { connection.rollback(); throw exception; }
    finally { connection.setAutoCommit(true); }
  }
  @Override public void close() throws SQLException { connection.close(); }
}
