package app;

import java.math.BigDecimal;

record TotalMoeda(int count, BigDecimal deposits, BigDecimal withdrawals, BigDecimal net) {}
