package app;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

interface ImportadorTransacoes {
  boolean suporta(Path arquivo);

  List<Transacao> importar(Path arquivo) throws IOException;
}
