package app;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Currency;
import java.util.List;
import java.util.Optional;

final class TransactionStore implements AutoCloseable {
    private final Connection connection;

    TransactionStore(String url, String user, String password) throws SQLException {
        connection = DriverManager.getConnection(url, user, password);
        try (var statement = connection.createStatement()) {
            statement.execute("""
                CREATE TABLE IF NOT EXISTS transactions (
                    id TEXT PRIMARY KEY, kind TEXT NOT NULL,
                    amount NUMERIC NOT NULL CHECK (amount > 0),
                    currency CHAR(3) NOT NULL
                )""");
        } catch (SQLException error) {
            connection.close();
            throw error;
        }
    }

    void save(List<Transacao> transactions) throws SQLException {
        connection.setAutoCommit(false);
        try (var insert = connection.prepareStatement("""
            INSERT INTO transactions(id,kind,amount,currency) VALUES (?,?,?,?)
            ON CONFLICT(id) DO UPDATE SET kind=EXCLUDED.kind,amount=EXCLUDED.amount,currency=EXCLUDED.currency
            """)) {
            for (Transacao item : transactions) {
                insert.setString(1,item.id());
                insert.setString(2,item.type().name());
                insert.setBigDecimal(3,item.value());
                insert.setString(4,item.currency().getCurrencyCode());
                insert.addBatch();
            }
            insert.executeBatch();
            connection.commit();
        } catch (SQLException error) {
            connection.rollback();
            throw error;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    Optional<Transacao> find(String id) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT * FROM transactions WHERE id=?")) {
            statement.setString(1,id);
            try (var result = statement.executeQuery()) {
                if (!result.next()) return Optional.empty();
                return Optional.of(new Transacao(result.getString("id"), TipoTransacao.valueOf(result.getString("kind")),
                    result.getBigDecimal("amount"), Currency.getInstance(result.getString("currency"))));
            }
        }
    }

    @Override public void close() throws SQLException { connection.close(); }
}
