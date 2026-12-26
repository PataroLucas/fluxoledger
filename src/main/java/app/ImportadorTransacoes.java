package app;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

interface ImportadorTransacoes {
  boolean suporta(Path arquivo);

  List<Transacao> importar(Path arquivo) throws IOException;

  default List<LinhaLote> importarLote(Path arquivo, LadoLote lado) throws IOException {
    if (!suporta(arquivo)) throw new IOException("Formato não suportado pelo importador");
    return LeitorLote.ler(arquivo, lado);
  }
}
