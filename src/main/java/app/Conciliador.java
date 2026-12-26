package app;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

final class Conciliador {
  RelatorioConciliacao conciliar(List<RegistroConciliavel> external,
      List<RegistroConciliavel> internal) {
    var results = new ArrayList<ResultadoConciliacao>();
    var usedExternal = new HashSet<Integer>();
    var usedInternal = new HashSet<Integer>();
    var externalById = canonicalize(external, true, usedExternal, results);
    var internalById = canonicalize(internal, false, usedInternal, results);
    var externalIds = external.stream().map(RegistroConciliavel::id)
        .filter(id -> id != null).collect(Collectors.toSet());

    var claims = internalById.values().stream()
        .filter(row -> row.transacaoId() != null)
        .collect(Collectors.groupingBy(RegistroConciliavel::transacaoId, LinkedHashMap::new,
            Collectors.toList()));
    for (var claim : claims.entrySet()) {
      var candidates = claim.getValue().stream().sorted(byPosition()).toList();
      candidates.forEach(row -> usedInternal.add(row.position()));
      var target = externalById.get(claim.getKey());
      if (candidates.size() > 1) {
        if (target != null) usedExternal.add(target.position());
        results.add(result(ResultadoConciliacao.Status.AMBIGUOUS, "transacaoId",
            List.of("MULTIPLE_EXPLICIT_CLAIMS"), target == null ? List.of() : List.of(target), candidates, null));
      } else if (target == null || usedExternal.contains(target.position())) {
        results.add(result(ResultadoConciliacao.Status.MISSING_EXTERNAL, "transacaoId",
            List.of(target == null && !externalIds.contains(claim.getKey())
                ? "EXPLICIT_TARGET_NOT_FOUND" : "EXPLICIT_TARGET_INELIGIBLE"),
            List.of(), candidates, null));
      } else {
        usedExternal.add(target.position());
        results.add(pair(target, candidates.get(0), "transacaoId"));
      }
    }

    reconcileByReference(externalById.values(), internalById.values(), usedExternal, usedInternal, results);
    externalById.values().stream().filter(row -> !usedExternal.contains(row.position()))
        .forEach(row -> results.add(missing(row, true)));
    internalById.values().stream().filter(row -> !usedInternal.contains(row.position()))
        .forEach(row -> results.add(missing(row, false)));

    results.sort(Comparator
        .comparingInt(Conciliador::externalPosition)
        .thenComparingInt(Conciliador::internalPosition));
    return new RelatorioConciliacao(results, totals(externalById.values()), totals(internalById.values()));
  }

  private static Map<String, TotalMoeda> totals(Collection<RegistroConciliavel> rows) {
    var grouped = rows.stream().collect(Collectors.groupingBy(row -> row.currency().getCurrencyCode()));
    var totals = new LinkedHashMap<String, TotalMoeda>();
    grouped.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
      var currency = entry.getValue().get(0).currency();
      var deposits = BigDecimal.ZERO.setScale(currency.getDefaultFractionDigits());
      var withdrawals = BigDecimal.ZERO.setScale(currency.getDefaultFractionDigits());
      for (var row : entry.getValue()) {
        if (row.type() == TipoTransacao.DEPOSITO) deposits = deposits.add(row.value());
        else withdrawals = withdrawals.add(row.value());
      }
      totals.put(entry.getKey(), new TotalMoeda(entry.getValue().size(), deposits, withdrawals,
          deposits.subtract(withdrawals)));
    });
    return totals;
  }

  private static Map<String, RegistroConciliavel> canonicalize(List<RegistroConciliavel> rows,
      boolean isExternal, Set<Integer> used, List<ResultadoConciliacao> results) {
    var byId = rows.stream().sorted(byPosition()).filter(RegistroConciliavel::valid)
        .collect(Collectors.groupingBy(RegistroConciliavel::id, LinkedHashMap::new,
            Collectors.toList()));
    rows.stream().filter(row -> !row.valid()).forEach(row -> {
      used.add(row.position());
      results.add(result(ResultadoConciliacao.Status.INVALID, null,
          List.of(row.invalidReason()), isExternal ? List.of(row) : List.of(),
          isExternal ? List.of() : List.of(row), null));
    });

    var canonical = new LinkedHashMap<String, RegistroConciliavel>();
    for (var group : byId.values()) {
      var first = group.get(0);
      if (group.stream().allMatch(first::sameContent)) {
        canonical.put(first.id(), first);
        for (int i = 1; i < group.size(); i++) {
          var duplicate = group.get(i);
          used.add(duplicate.position());
          results.add(result(ResultadoConciliacao.Status.DUPLICATE, null,
              List.of("DUPLICATE_OF_POSITION_" + first.position()),
              isExternal ? List.of(duplicate) : List.of(),
              isExternal ? List.of() : List.of(duplicate), null));
        }
      } else {
        for (var row : group) {
          used.add(row.position());
          results.add(result(ResultadoConciliacao.Status.DUPLICATE_CONFLICT, null,
              List.of("CONFLICTING_CONTENT_FOR_ID"), isExternal ? List.of(row) : List.of(),
              isExternal ? List.of() : List.of(row), null));
        }
      }
    }
    return canonical;
  }

  private static void reconcileByReference(Collection<RegistroConciliavel> external,
      Collection<RegistroConciliavel> internal, Set<Integer> usedExternal,
      Set<Integer> usedInternal, List<ResultadoConciliacao> results) {
    var externalGroups = external.stream().filter(row -> !usedExternal.contains(row.position()))
        .filter(row -> row.reference() != null).collect(Collectors.groupingBy(Conciliador::key));
    var internalGroups = internal.stream().filter(row -> !usedInternal.contains(row.position()))
        .filter(row -> row.transacaoId() == null && row.reference() != null)
        .collect(Collectors.groupingBy(Conciliador::key));
    var keys = new TreeSet<String>();
    keys.addAll(externalGroups.keySet());
    keys.addAll(internalGroups.keySet());
    for (var key : keys) {
      var ext = externalGroups.getOrDefault(key, List.of()).stream().sorted(byPosition()).toList();
      var in = internalGroups.getOrDefault(key, List.of()).stream().sorted(byPosition()).toList();
      if (ext.isEmpty() || in.isEmpty()) continue;
      ext.forEach(row -> usedExternal.add(row.position()));
      in.forEach(row -> usedInternal.add(row.position()));
      if (ext.size() == 1 && in.size() == 1) {
        results.add(pair(ext.get(0), in.get(0), "reference,date,type"));
      } else {
        results.add(result(ResultadoConciliacao.Status.AMBIGUOUS, "reference,date,type",
            List.of("MULTIPLE_REFERENCE_CANDIDATES"), ext, in, null));
      }
    }
  }

  private static ResultadoConciliacao pair(RegistroConciliavel external,
      RegistroConciliavel internal, String association) {
    var reasons = new ArrayList<String>();
    if (!external.currency().equals(internal.currency())) reasons.add("CURRENCY_MISMATCH");
    if (external.type() != internal.type()) reasons.add("TYPE_MISMATCH");
    if (!external.date().equals(internal.date())) reasons.add("DATE_MISMATCH");
    BigDecimal delta = null;
    if (external.currency().equals(internal.currency())) {
      var transaction = new Transacao(external.id(), external.type(), external.value(), external.currency());
      var entry = new Lancamento(internal.id(), external.id(), internal.value(), internal.currency());
      delta = new Divergencia(transaction, entry).diferenca();
      if (delta.signum() != 0) reasons.add("AMOUNT_MISMATCH");
    }
    var status = reasons.isEmpty() ? ResultadoConciliacao.Status.MATCH
        : ResultadoConciliacao.Status.valueOf(reasons.get(0));
    return result(status, association, reasons, List.of(external), List.of(internal), delta);
  }

  private static ResultadoConciliacao missing(RegistroConciliavel row, boolean external) {
    boolean noKey = row.reference() == null;
    return external
        ? result(ResultadoConciliacao.Status.MISSING_INTERNAL, null,
            List.of(noKey ? "NO_KEY" : "NO_CANDIDATE"), List.of(row), List.of(), null)
        : result(ResultadoConciliacao.Status.MISSING_EXTERNAL, null,
            List.of(noKey ? "NO_KEY" : "NO_CANDIDATE"), List.of(), List.of(row), null);
  }

  private static ResultadoConciliacao result(ResultadoConciliacao.Status status, String association,
      List<String> reasons, List<RegistroConciliavel> external,
      List<RegistroConciliavel> internal, BigDecimal delta) {
    return new ResultadoConciliacao(status, association, reasons,
        external.stream().sorted(Comparator.comparing(RegistroConciliavel::id,
            Comparator.nullsLast(String::compareTo)).thenComparingInt(RegistroConciliavel::position)).toList(),
        internal.stream().sorted(Comparator.comparing(RegistroConciliavel::id,
            Comparator.nullsLast(String::compareTo)).thenComparingInt(RegistroConciliavel::position)).toList(), delta);
  }

  private static String key(RegistroConciliavel row) {
    return row.reference() + "\u0000" + row.date() + "\u0000" + row.type();
  }

  private static Comparator<RegistroConciliavel> byPosition() {
    return Comparator.comparingInt(RegistroConciliavel::position);
  }

  private static int externalPosition(ResultadoConciliacao result) {
    return result.external().isEmpty() ? Integer.MAX_VALUE
        : result.external().stream().mapToInt(RegistroConciliavel::position).min().orElse(Integer.MAX_VALUE);
  }

  private static int internalPosition(ResultadoConciliacao result) {
    return result.internal().isEmpty() ? Integer.MAX_VALUE
        : result.internal().stream().mapToInt(RegistroConciliavel::position).min().orElse(Integer.MAX_VALUE);
  }
}
