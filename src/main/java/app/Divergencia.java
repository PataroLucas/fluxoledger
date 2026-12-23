package app;

import java.math.BigDecimal;

record Divergencia(Transacao transacao, Lancamento lancamento) {
  public Divergencia {
    if (transacao == null || lancamento == null) {
      throw new IllegalArgumentException("transacao e lancamento são obrigatórios");
    }
    if (!transacao.currency().equals(lancamento.currency())) {
      throw new IllegalArgumentException("As moedas devem ser iguais");
    }
  }

  public BigDecimal diferenca() {
    return transacao.value().subtract(lancamento.value());
  }
}
