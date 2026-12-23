package app;

import java.io.BufferedReader;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;

public class ImportadorCsv implements ImportadorTransacoes {
  private static final String CABECALHO = "id,type,value,currency";

  @Override
  public boolean suporta(Path arquivo) {
    return arquivo.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".csv");
  }

  @Override
  public List<Transacao> importar(Path arquivo) throws IOException {
    List<Transacao> transacoes = new ArrayList<>();
    try (BufferedReader leitor = Files.newBufferedReader(arquivo)) {
      String linha = leitor.readLine();
      if (linha == null || !linha.trim().equals(CABECALHO)) {
        throw new IOException("CSV deve começar com o cabeçalho: " + CABECALHO);
      }

      int numeroLinha = 1;
      while ((linha = leitor.readLine()) != null) {
        numeroLinha++;
        if (linha.isBlank()) {
          continue;
        }

        // shortcut: CSV values cannot contain commas; use a CSV parser if quoted fields are needed.
        String[] campos = linha.split(",", -1);
        if (campos.length != 4) {
          throw new IOException("CSV inválido na linha " + numeroLinha + ": esperado 4 colunas");
        }

        try {
          transacoes.add(new Transacao(
              campos[0].trim(),
              TipoTransacao.fromJson(campos[1]),
              new BigDecimal(campos[2].trim()),
              Currency.getInstance(campos[3].trim().toUpperCase())));
        } catch (RuntimeException e) {
          throw new IOException("CSV inválido na linha " + numeroLinha + ": " + e.getMessage(), e);
        }
      }
    }
    return transacoes;
  }
}
