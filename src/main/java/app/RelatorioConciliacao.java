package app;

import java.util.List;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

record RelatorioConciliacao(List<ResultadoConciliacao> items,
    Map<String, TotalMoeda> externalTotals, Map<String, TotalMoeda> internalTotals) {
  RelatorioConciliacao {
    items = List.copyOf(items);
    externalTotals = Collections.unmodifiableMap(new TreeMap<>(externalTotals));
    internalTotals = Collections.unmodifiableMap(new TreeMap<>(internalTotals));
  }
}
