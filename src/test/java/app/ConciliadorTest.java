package app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

class ConciliadorTest {
  private static final Currency BRL = Currency.getInstance("BRL");
  private static final Currency USD = Currency.getInstance("USD");
  private static final LocalDate DAY1 = LocalDate.parse("2026-12-01");
  private static final LocalDate DAY2 = LocalDate.parse("2026-12-02");

  @Test
  void reconcilesTheDocumentedExampleWithoutPairingByAmountOrId() {
    var external = List.of(
        row("X1", 2, TipoTransacao.DEPOSITO, "100.00", BRL, DAY1, "R1", null),
        row("X2", 3, TipoTransacao.SAQUE, "20.00", BRL, DAY1, "R2", null),
        row("X3", 4, TipoTransacao.DEPOSITO, "10.00", USD, DAY1, "R3", null),
        row("X4", 5, TipoTransacao.DEPOSITO, "7.00", BRL, DAY2, "R4", null),
        row("X5", 6, TipoTransacao.DEPOSITO, "5.00", BRL, DAY2, "R5", null),
        row("X5", 7, TipoTransacao.DEPOSITO, "5.00", BRL, DAY2, "R5", null),
        invalid("X6", 8, "INVALID_VALUE"),
        row("X7", 9, TipoTransacao.DEPOSITO, "8.00", BRL, DAY2, "R7", null));
    var internal = List.of(
        row("X1", 1, TipoTransacao.DEPOSITO, "100.00", BRL, DAY1, "R1", "X1"),
        row("I2", 2, TipoTransacao.SAQUE, "18.00", BRL, DAY1, "R2", "X2"),
        row("I3", 3, TipoTransacao.DEPOSITO, "10.00", BRL, DAY1, "R3", "X3"),
        row("I5a", 4, TipoTransacao.DEPOSITO, "5.00", BRL, DAY2, "R5", null),
        row("I5b", 5, TipoTransacao.DEPOSITO, "6.00", BRL, DAY2, "R5", null),
        row("I7", 6, TipoTransacao.DEPOSITO, "8.00", BRL, DAY2, "R7", null),
        row("I8", 7, TipoTransacao.DEPOSITO, "7.00", BRL, DAY2, "R8", null));

    var report = new Conciliador().conciliar(external, internal);
    var results = report.items();
    Map<String, ResultadoConciliacao.Status> byIds = results.stream()
        .collect(Collectors.toMap(ConciliadorTest::ids, ResultadoConciliacao::status));

    assertEquals(9, results.size());
    assertEquals(ResultadoConciliacao.Status.MATCH, byIds.get("X1|X1"));
    assertEquals(ResultadoConciliacao.Status.AMOUNT_MISMATCH, byIds.get("X2|I2"));
    assertEquals(ResultadoConciliacao.Status.CURRENCY_MISMATCH, byIds.get("X3|I3"));
    assertEquals(ResultadoConciliacao.Status.MISSING_INTERNAL, byIds.get("X4|"));
    assertEquals(ResultadoConciliacao.Status.AMBIGUOUS, byIds.get("X5|I5a,I5b"));
    assertEquals(ResultadoConciliacao.Status.DUPLICATE, byIds.get("X5|"));
    assertEquals(ResultadoConciliacao.Status.INVALID, byIds.get("X6|"));
    assertEquals(ResultadoConciliacao.Status.MATCH, byIds.get("X7|I7"));
    assertEquals(ResultadoConciliacao.Status.MISSING_EXTERNAL, byIds.get("|I8"));
    var currencyMismatch = results.stream()
        .filter(result -> result.status() == ResultadoConciliacao.Status.CURRENCY_MISMATCH)
        .findFirst().orElseThrow();
    assertNull(currencyMismatch.delta());
    assertEquals(new BigDecimal("2.00"), results.stream()
        .filter(result -> result.status() == ResultadoConciliacao.Status.AMOUNT_MISMATCH)
        .findFirst().orElseThrow().delta());
    assertEquals(List.of("X1", "X2", "X3", "X4", "X5", "X5", "X6", "X7", "I8"),
        results.stream().map(result -> result.external().isEmpty()
            ? result.internal().get(0).id()
            : result.external().get(0).id()).toList());
    assertEquals(new TotalMoeda(5, new BigDecimal("120.00"), new BigDecimal("20.00"),
        new BigDecimal("100.00")), report.externalTotals().get("BRL"));
    assertEquals(new TotalMoeda(1, new BigDecimal("10.00"), new BigDecimal("0.00"),
        new BigDecimal("10.00")), report.externalTotals().get("USD"));
    assertEquals(new TotalMoeda(7, new BigDecimal("136.00"), new BigDecimal("18.00"),
        new BigDecimal("118.00")), report.internalTotals().get("BRL"));
  }

  @Test
  void explicitClaimsAreGroupedBeforeMatchingAndNeverFallBack() {
    var external = List.of(row("E1", 1, TipoTransacao.DEPOSITO, "10.00", BRL,
        DAY1, "fallback", null));
    var internal = List.of(
        row("I1", 1, TipoTransacao.SAQUE, "9.00", BRL, DAY2, "other", "E1"),
        row("I2", 2, TipoTransacao.DEPOSITO, "10.00", BRL, DAY1, "fallback", "E1"),
        row("I3", 3, TipoTransacao.DEPOSITO, "10.00", BRL, DAY1, "fallback", "absent"));

    var results = new Conciliador().conciliar(external, internal).items();

    assertEquals(List.of(ResultadoConciliacao.Status.AMBIGUOUS,
        ResultadoConciliacao.Status.MISSING_EXTERNAL), results.stream()
        .map(ResultadoConciliacao::status).toList());
    assertEquals(List.of("E1"), results.get(0).external().stream().map(RegistroConciliavel::id).toList());
    assertEquals(List.of("I1", "I2"), results.get(0).internal().stream()
        .map(RegistroConciliavel::id).toList());
  }

  @Test
  void explicitPairReportsAllDifferencesInPriorityOrder() {
    var external = row("E", 1, TipoTransacao.DEPOSITO, "10.00", USD, DAY1, "R", null);
    var internal = row("I", 1, TipoTransacao.SAQUE, "8.00", BRL, DAY2, "R", "E");

    var result = new Conciliador().conciliar(List.of(external), List.of(internal)).items().get(0);

    assertEquals(ResultadoConciliacao.Status.CURRENCY_MISMATCH, result.status());
    assertEquals(List.of("CURRENCY_MISMATCH", "TYPE_MISMATCH", "DATE_MISMATCH"), result.reasons());
    assertNull(result.delta());
  }

  @Test
  void fallbackAmbiguityAndConflictingIdsAreOrderIndependent() {
    var external = List.of(
        row("E2", 2, TipoTransacao.DEPOSITO, "11.00", BRL, DAY1, "same", null),
        row("E1", 1, TipoTransacao.DEPOSITO, "10.00", BRL, DAY1, "same", null),
        row("C", 3, TipoTransacao.SAQUE, "1.00", BRL, DAY1, "c", null),
        row("C", 4, TipoTransacao.SAQUE, "2.00", BRL, DAY1, "c", null));
    var internal = List.of(row("I", 1, TipoTransacao.DEPOSITO, "10.00", BRL, DAY1, "same", null));

    var first = new Conciliador().conciliar(external, internal).items();
    var permuted = new Conciliador().conciliar(
        List.of(external.get(3), external.get(1), external.get(2), external.get(0)),
        List.of(internal.get(0))).items();

    assertEquals(List.of(ResultadoConciliacao.Status.AMBIGUOUS,
        ResultadoConciliacao.Status.DUPLICATE_CONFLICT,
        ResultadoConciliacao.Status.DUPLICATE_CONFLICT), first.stream()
        .map(ResultadoConciliacao::status).toList());
    assertEquals(first.stream().map(ConciliadorTest::signature).toList(),
        permuted.stream().map(ConciliadorTest::signature).toList());
    assertEquals(List.of("E1", "E2"), first.get(0).external().stream()
        .map(RegistroConciliavel::id).toList());
  }

  @Test
  void explicitReferenceToConflictingExternalIdIsIneligible() {
    var external = List.of(
        row("C", 1, TipoTransacao.DEPOSITO, "10.00", BRL, DAY1, "R", null),
        row("C", 2, TipoTransacao.DEPOSITO, "11.00", BRL, DAY1, "R", null));
    var internal = List.of(row("I", 1, TipoTransacao.DEPOSITO, "10.00", BRL, DAY1, "R", "C"));

    var result = new Conciliador().conciliar(external, internal).items().get(2);

    assertEquals(ResultadoConciliacao.Status.MISSING_EXTERNAL, result.status());
    assertEquals(List.of("EXPLICIT_TARGET_INELIGIBLE"), result.reasons());
  }

  private static RegistroConciliavel row(String id, int position, TipoTransacao type,
      String value, Currency currency, LocalDate date, String reference, String transactionId) {
    return RegistroConciliavel.valid(id, position, type, date, new BigDecimal(value), currency,
        reference, transactionId);
  }

  private static RegistroConciliavel invalid(String id, int position, String reason) {
    return RegistroConciliavel.invalid(id, position, reason);
  }

  private static String ids(ResultadoConciliacao result) {
    var externalIds = result.external().stream().map(RegistroConciliavel::id).sorted().collect(Collectors.joining(","));
    var internalIds = result.internal().stream().map(RegistroConciliavel::id).sorted().collect(Collectors.joining(","));
    return externalIds + "|" + internalIds;
  }

  private static String signature(ResultadoConciliacao result) {
    return result.status() + ":" + ids(result) + ":" + result.reasons();
  }
}
