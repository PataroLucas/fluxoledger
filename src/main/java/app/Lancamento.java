package app;

import java.math.BigDecimal;
import java.util.Currency;

record Lancamento(String id, String transacaoId, BigDecimal value, Currency currency) implements Identificavel {
  public Lancamento {
    if (id == null || id.isBlank()) {
      throw new IllegalArgumentException("id é obrigatório");
    }
    if (transacaoId == null || transacaoId.isBlank()) {
      throw new IllegalArgumentException("transacaoId é obrigatório");
    }
    if (value == null || value.signum() <= 0) {
      throw new IllegalArgumentException("value deve ser positivo");
    }
    if (currency == null) {
      throw new IllegalArgumentException("currency é obrigatório");
    }
  }

  @Override
  public String id() {
    return id;
  }
}
