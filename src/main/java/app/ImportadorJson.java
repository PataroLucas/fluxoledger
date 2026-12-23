package app;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;

public class ImportadorJson implements ImportadorTransacoes {
  private record ArquivoTransacoes(@JsonProperty("transacao") List<Transacao> transacoes) {}

  @Override
  public boolean suporta(Path arquivo) {
    return arquivo.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json");
  }

  @Override
  public List<Transacao> importar(Path arquivo) throws IOException {
    ArquivoTransacoes dados = new ObjectMapper().readValue(arquivo.toFile(), ArquivoTransacoes.class);
    if (dados.transacoes() == null) {
      throw new IOException("JSON deve conter a propriedade 'transacao'");
    }
    return dados.transacoes();
  }
}
