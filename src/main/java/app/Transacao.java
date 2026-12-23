package app;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;

record Transacao(String id, TipoTransacao type, BigDecimal value, Currency currency) implements Identificavel {

  public Transacao {
    if (id == null || id.isBlank()) {
      throw new IllegalArgumentException("id é obrigatorio");
    }
    if (type == null) {
      throw new IllegalArgumentException("type é obrigatorio");
    }
    if (value == null || value.signum() <= 0) {
      throw new IllegalArgumentException("value deve ser positivo");
    }
    if (currency == null) {
      throw new IllegalArgumentException("currency é obrigatorio");
    }

    int scale = currency.getDefaultFractionDigits();
    if (scale < 0) {
      throw new IllegalArgumentException("Moeda sem escala fracionaria suportada");
    }

    try {
      value = value.setScale(scale, RoundingMode.UNNECESSARY);
    } catch (ArithmeticException e) {
      throw new IllegalArgumentException(
          "value tem casas decimais além das permitidas para " + currency, e);
    }
  }
}
