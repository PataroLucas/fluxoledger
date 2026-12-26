package app;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Scanner;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Currency;
import java.util.UUID;
import java.sql.SQLException;
import com.fasterxml.jackson.databind.ObjectMapper;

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
    if (args.length > 0 && "reconcile".equals(args[0])) {
      try { reconcile(args); }
      catch (IllegalArgumentException | IOException exception) { System.err.println("{\"code\":\"INVALID_INPUT\"}"); System.exit(2); }
      catch (java.sql.SQLException | RuntimeException exception) { System.err.println("{\"code\":\"RECONCILE_FAILED\"}"); System.exit(1); }
      return;
    }
    if (args.length > 0 && "report".equals(args[0])) {
      try { report(args); }
      catch (IllegalArgumentException exception) { System.err.println("{\"code\":\"INVALID_INPUT\"}"); System.exit(2); }
      catch (IOException | java.sql.SQLException | RuntimeException exception) { System.err.println("{\"code\":\"REPORT_FAILED\"}"); System.exit(1); }
      return;
    }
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

  private static void reconcile(String[] args) throws IOException, java.sql.SQLException {
    var options = new java.util.LinkedHashMap<String,String>();
    for (int index = 1; index < args.length; index += 2) {
      if (index + 1 >= args.length || !args[index].startsWith("--") || options.put(args[index], args[index + 1]) != null) {
        throw new IllegalArgumentException("Uso: reconcile --external arquivo --internal arquivo --out relatório [--previous UUID]");
      }
    }
    for (String name : options.keySet()) if (!List.of("--external","--internal","--out","--previous").contains(name)) {
      throw new IllegalArgumentException("Opção desconhecida: " + name);
    }
    Path externalFile = Path.of(required(options, "--external"));
    Path internalFile = Path.of(required(options, "--internal"));
    Path output = Path.of(required(options, "--out")).toAbsolutePath();
    if (output.equals(externalFile.toAbsolutePath()) || output.equals(internalFile.toAbsolutePath())) throw new IllegalArgumentException("Saída não pode sobrescrever uma entrada");
    if (Files.exists(output)) throw new IOException("Arquivo de saída já existe");
    String url = System.getenv("DATABASE_URL");
    if (url == null || url.isBlank()) throw new IllegalStateException("DATABASE_URL é obrigatório para reconcile");
    UUID previous = options.containsKey("--previous") ? UUID.fromString(options.get("--previous")) : null;
    var externalRows = LeitorLote.ler(externalFile, LadoLote.EXTERNAL);
    var internalRows = LeitorLote.ler(internalFile, LadoLote.INTERNAL);
    var report = new Conciliador().conciliar(toDomain(externalRows), toDomain(internalRows));
    String user = System.getenv().getOrDefault("DATABASE_USER", "app");
    String password = System.getenv().getOrDefault("DATABASE_PASSWORD", "local-dev");
    try (var batches = new BatchStore(url,user,password)) {
      UUID runId;
      String savedReport;
      batches.beginTransaction();
      try {
        var pair = batches.savePair(externalFile,externalRows,internalFile,internalRows);
        try (var runs = new ReconcileStore(batches.connection())) {
          var saved = runs.save(pair.externalBatch(),pair.internalBatch(),previous,report);
          runId = saved.id();
          savedReport = runs.export(runId);
        }
        batches.commitTransaction();
      } catch (SQLException | IOException | RuntimeException exception) {
        batches.rollbackTransaction();
        throw exception;
      }
      writeAtomic(output, savedReport.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      long invalid = java.util.stream.Stream.concat(externalRows.stream(),internalRows.stream()).filter(row -> !row.valida()).count();
      System.out.printf("{\"runId\":\"%s\",\"items\":%d,\"invalid\":%d}%n",runId,report.items().size(),invalid);
    }
  }

  private static void report(String[] args) throws IOException, java.sql.SQLException {
    var options = options(args, "report --run UUID --out arquivo.json");
    for (String option : options.keySet()) if (!List.of("--run","--out").contains(option)) throw new IllegalArgumentException("Opção desconhecida: " + option);
    UUID run = UUID.fromString(required(options,"--run"));
    Path output = Path.of(required(options,"--out")).toAbsolutePath();
    String url = System.getenv("DATABASE_URL");
    if (url == null || url.isBlank()) throw new IllegalStateException("DATABASE_URL é obrigatório para report");
    try (var store = new ReconcileStore(url,System.getenv().getOrDefault("DATABASE_USER","app"),
        System.getenv().getOrDefault("DATABASE_PASSWORD","local-dev"))) {
      writeAtomic(output,store.export(run).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
  }

  private static java.util.Map<String,String> options(String[] args, String usage) {
    var options = new java.util.LinkedHashMap<String,String>();
    for (int index = 1; index < args.length; index += 2) {
      if (index + 1 >= args.length || !args[index].startsWith("--") || options.put(args[index],args[index+1]) != null) {
        throw new IllegalArgumentException("Uso: " + usage);
      }
    }
    return options;
  }

  private static String required(java.util.Map<String,String> options, String key) {
    String value = options.get(key);
    if (value == null || value.isBlank()) throw new IllegalArgumentException("Opção obrigatória: " + key);
    return value;
  }

  private static List<RegistroConciliavel> toDomain(List<LinhaLote> rows) {
    return rows.stream().map(row -> row.valida()
        ? RegistroConciliavel.valid(row.id(),row.posicao(),row.type(),row.date(),row.valor(),row.currency(),row.reference(),row.transacaoId())
        : RegistroConciliavel.invalid(row.id(),row.posicao(),row.erro())).toList();
  }

  private static void writeAtomic(Path output, byte[] data) throws IOException {
    Path parent = output.getParent();
    if (parent == null || !Files.isDirectory(parent)) throw new IOException("Diretório de saída não existe");
    if (Files.exists(output)) throw new IOException("Arquivo de saída já existe");
    Path temporary = Files.createTempFile(parent,".fluxoledger-", ".tmp");
    try {
      Files.write(temporary,data);
      Files.move(temporary,output,StandardCopyOption.ATOMIC_MOVE);
    } finally { Files.deleteIfExists(temporary); }
  }
}
