package app;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Currency;

record RegistroConciliavel(String id, int position, TipoTransacao type, LocalDate date,
    BigDecimal value, Currency currency, String reference, String transacaoId, String invalidReason) {

  static RegistroConciliavel valid(String id, int position, TipoTransacao type, LocalDate date,
      BigDecimal value, Currency currency, String reference, String transacaoId) {
    if (id == null || id.isBlank() || position < 1 || type == null || date == null
        || value == null || value.signum() <= 0 || currency == null) {
      throw new IllegalArgumentException("Registro válido incompleto");
    }
    int scale = currency.getDefaultFractionDigits();
    if (scale < 0) {
      throw new IllegalArgumentException("Moeda sem escala fracionária suportada");
    }
    value = value.setScale(scale, RoundingMode.UNNECESSARY);
    reference = blankToNull(reference);
    transacaoId = blankToNull(transacaoId);
    return new RegistroConciliavel(id, position, type, date, value, currency, reference,
        transacaoId, null);
  }

  static RegistroConciliavel invalid(String id, int position, String reason) {
    if (position < 1 || reason == null || reason.isBlank()) {
      throw new IllegalArgumentException("Registro inválido incompleto");
    }
    return new RegistroConciliavel(blankToNull(id), position, null, null, null, null, null,
        null, reason);
  }

  boolean valid() {
    return invalidReason == null;
  }

  boolean sameContent(RegistroConciliavel other) {
    return type == other.type && date.equals(other.date) && value.compareTo(other.value) == 0
        && currency.equals(other.currency) && equal(reference, other.reference)
        && equal(transacaoId, other.transacaoId);
  }

  private static String blankToNull(String value) {
    if (value == null || value.isBlank()) return null;
    return value.trim();
  }

  private static boolean equal(String a, String b) {
    return a == null ? b == null : a.equals(b);
  }
}
