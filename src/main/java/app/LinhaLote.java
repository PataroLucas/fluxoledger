package app;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Currency;

record LinhaLote(LadoLote lado, int posicao, String id, String transacaoId, String reference,
                 LocalDate date, TipoTransacao type, BigDecimal valor, Currency currency,
                 String erro) {
  boolean valida() { return erro == null; }
}
