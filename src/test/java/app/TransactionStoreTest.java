package app;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

class TransactionStoreTest {
    @Test
    @EnabledIfEnvironmentVariable(named="DATABASE_URL",matches=".+")
    void persistsAndUpdatesTransactions() throws Exception {
        String id = UUID.randomUUID().toString();
        String user = System.getenv().getOrDefault("DATABASE_USER", "app");
        String password = System.getenv().getOrDefault("DATABASE_PASSWORD", "local-dev");
        try (var store = new TransactionStore(System.getenv("DATABASE_URL"), user, password)) {
            store.save(List.of(new Transacao(id,TipoTransacao.DEPOSITO,new BigDecimal("23.99"),Currency.getInstance("BRL"))));
            assertEquals(new BigDecimal("23.99"),store.find(id).orElseThrow().value());
            store.save(List.of(new Transacao(id,TipoTransacao.DEPOSITO,new BigDecimal("25.00"),Currency.getInstance("BRL"))));
            assertEquals(new BigDecimal("25.00"),store.find(id).orElseThrow().value());
        }
    }
}
