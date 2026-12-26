package app;

import java.math.BigDecimal;
import java.util.List;

record ResultadoConciliacao(Status status, String association, List<String> reasons,
    List<RegistroConciliavel> external, List<RegistroConciliavel> internal, BigDecimal delta) {
  enum Status {
    MATCH, AMOUNT_MISMATCH, DATE_MISMATCH, TYPE_MISMATCH, CURRENCY_MISMATCH,
    MISSING_INTERNAL, MISSING_EXTERNAL, AMBIGUOUS, DUPLICATE, DUPLICATE_CONFLICT, INVALID
  }

  ResultadoConciliacao {
    reasons = List.copyOf(reasons);
    external = List.copyOf(external);
    internal = List.copyOf(internal);
  }
}
