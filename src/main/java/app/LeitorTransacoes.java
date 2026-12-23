package app;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Scanner;

public class LeitorTransacoes {

  static <T extends Identificavel> Optional<T> searchById(List<T> itens, String id) {
    if (id == null || id.isBlank()) {
      return Optional.empty();
    }

    String buscado = id.trim();
    return itens.stream()
        .filter(item -> item.id().equalsIgnoreCase(buscado))
        .findFirst();
  }

  public static void main(String[] args) throws IOException, java.sql.SQLException {
    if (args.length != 1) {
      throw new IllegalArgumentException("Informe o caminho de um arquivo CSV ou JSON");
    }

    Path arquivo = Path.of(args[0]);
    ImportadorTransacoes importador = ServiceLoader.load(ImportadorTransacoes.class).stream()
        .map(ServiceLoader.Provider::get)
        .filter(candidato -> candidato.suporta(arquivo))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException(
            "Formato não suportado para o arquivo: " + arquivo));

    List<Transacao> transacoes = importador.importar(arquivo);
    String url = System.getenv("DATABASE_URL");
    if (url != null && !url.isBlank()) {
      try (var store = new TransactionStore(url, System.getenv().getOrDefault("DATABASE_USER", "app"),
          System.getenv().getOrDefault("DATABASE_PASSWORD", "local-dev"))) {
        store.save(transacoes);
        System.out.printf("Persistidas %d transações no PostgreSQL.%n", transacoes.size());
      }
    }
    for (Transacao transacao : transacoes) {
      System.out.printf("Transação [%s] | Tipo: %s | Valor: %s | Moeda: %s.%n",
          transacao.id(), transacao.type(), transacao.value(), transacao.currency().getCurrencyCode());
    }

    try (Scanner scanner = new Scanner(System.in)) {
      if (scanner.hasNext()) {
        String id = scanner.next();
        searchById(transacoes, id)
            .ifPresent(transacao -> System.out.printf("Busca: %s | Tipo: %s | Valor: %s %s%n",
                transacao.id(), transacao.type(), transacao.value(), transacao.currency().getCurrencyCode()));
      }
    }
  }
}
