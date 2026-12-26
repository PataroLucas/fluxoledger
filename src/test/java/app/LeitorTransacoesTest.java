package app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Currency;
import java.util.List;
import java.util.ServiceLoader;

import org.junit.jupiter.api.Test;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;

class LeitorTransacoesTest {
  private static final Currency BRL = Currency.getInstance("BRL");
  private static final Currency JPY = Currency.getInstance("JPY");
  private static final Currency KWD = Currency.getInstance("KWD");

  record ArquivoLancamentos(@JsonProperty("lancamento") java.util.List<Lancamento> lancamentos) {}

  @Test
  void serviceLoaderDiscoversJsonAndCsvImporters() {
    var importadores = ServiceLoader.load(ImportadorTransacoes.class).stream()
        .map(ServiceLoader.Provider::get)
        .toList();

    assertEquals(2, importadores.size());
    assertTrue(importadores.stream().anyMatch(importador -> importador.suporta(Path.of("transacoes.json"))));
    assertTrue(importadores.stream().anyMatch(importador -> importador.suporta(Path.of("transacoes.csv"))));
  }

  @Test
  void existingProvidersAlsoReadNewBatchSides() throws Exception {
    var csv = java.nio.file.Files.createTempFile("external", ".csv");
    try {
      java.nio.file.Files.writeString(csv, "id,type,value,currency,date,reference\nX1,DEPOSITO,10,BRL,2026-12-01,R1\n");
      var importer = ServiceLoader.load(ImportadorTransacoes.class).stream()
          .map(ServiceLoader.Provider::get).filter(candidate -> candidate.suporta(csv)).findFirst().orElseThrow();
      assertEquals(1, importer.importarLote(csv, LadoLote.EXTERNAL).size());
    } finally { java.nio.file.Files.deleteIfExists(csv); }
  }

  @Test
  void importJsonTransactions() throws Exception {
    var arquivo = Path.of(getClass().getResource("/transacoes.json").toURI());
    List<Transacao> transacoes = new ImportadorJson().importar(arquivo);

    assertEquals(2, transacoes.size());
    assertEquals(new BigDecimal("150.50"), transacoes.get(0).value());
  }

  @Test
  void importCsvTransactions() throws Exception {
    var arquivo = Path.of(getClass().getResource("/transacoes.csv").toURI());
    List<Transacao> transacoes = new ImportadorCsv().importar(arquivo);

    assertEquals(2, transacoes.size());
    assertEquals("T1", transacoes.get(0).id());
    assertEquals(new BigDecimal("150.50"), transacoes.get(0).value());
  }

  @Test
  void rejectInvalidCsvWithLineNumber() throws Exception {
    var arquivo = Path.of(getClass().getResource("/transacoes-invalido.csv").toURI());
    var exception = assertThrows(IOException.class, () -> new ImportadorCsv().importar(arquivo));

    assertTrue(exception.getMessage().contains("linha 2"));
  }

  @Test
  void readAndSearchLancamentoById() throws Exception {
    var arquivo = new ObjectMapper().readValue("""
        {"lancamento":[{"id":"L1","transacaoId":"T1","value":150.50,"currency":"BRL"}]}
        """, ArquivoLancamentos.class);

    var encontrado = LeitorTransacoes.searchById(arquivo.lancamentos(), "l1");

    assertTrue(encontrado.isPresent());
    assertEquals(new BigDecimal("150.50"), encontrado.orElseThrow().value());
  }

  @Test
  void rejectUnknownTransactionTypeWithClearError() {
    var exception = assertThrows(IllegalArgumentException.class,
        () -> TipoTransacao.fromJson("transferencia"));

    assertTrue(exception.getMessage().contains("type inválido"));
  }

  @Test
  void rejectInvalidEntryFieldsImmediately() {
    var exception = assertThrows(IllegalArgumentException.class,
        () -> new Lancamento("L1", " ", new BigDecimal("10.00"), BRL));

    assertEquals("transacaoId é obrigatório", exception.getMessage());
  }

  @Test
  void acceptValidTransactionAndNormalizeScale() {
    var transaction = new Transacao("B1", TipoTransacao.DEPOSITO, new BigDecimal("100"), BRL);

    assertEquals(new BigDecimal("100.00"), transaction.value());
  }

  @Test
  void rejectNoIdTransaction() {
    assertThrows(IllegalArgumentException.class,
        () -> new Transacao(" ", TipoTransacao.DEPOSITO, new BigDecimal("10.00"), BRL));
  }

  @Test
  void rejectNoTypeTransaction() {
    assertThrows(IllegalArgumentException.class,
        () -> new Transacao("B2", null, new BigDecimal("10.00"), BRL));
  }

  @Test
  void rejectValueZeroOrNegative() {
    assertThrows(IllegalArgumentException.class,
        () -> new Transacao("B3", TipoTransacao.DEPOSITO, new BigDecimal("0.00"), BRL));

    assertThrows(IllegalArgumentException.class,
        () -> new Transacao("B4", TipoTransacao.SAQUE, new BigDecimal("-1.00"), BRL));
  }

  @Test
  void rejectCasasDecimaisQueExigemArredondamento() {
    assertThrows(IllegalArgumentException.class,
        () -> new Transacao("B5", TipoTransacao.DEPOSITO, new BigDecimal("10.123"), BRL));
  }

  @Test
  void validateScaleAccordingToCurrency() {
    assertEquals(new BigDecimal("100"), new Transacao("J1", TipoTransacao.DEPOSITO,
        new BigDecimal("100"), JPY).value());
    assertThrows(IllegalArgumentException.class,
        () -> new Transacao("J2", TipoTransacao.DEPOSITO, new BigDecimal("100.01"), JPY));

    assertEquals(new BigDecimal("1.234"), new Transacao("K1", TipoTransacao.DEPOSITO,
        new BigDecimal("1.234"), KWD).value());
    assertThrows(IllegalArgumentException.class,
        () -> new Transacao("K2", TipoTransacao.DEPOSITO, new BigDecimal("1.2345"), KWD));
  }

  @Test
  void rejectTransactionWithoutCurrency() {
    assertThrows(IllegalArgumentException.class,
        () -> new Transacao("B6", TipoTransacao.DEPOSITO, new BigDecimal("10.00"), null));
  }

  @Test
  void rejectZeroAndNegativeEntryValues() {
    assertThrows(IllegalArgumentException.class,
        () -> new Lancamento("L2", "T1", BigDecimal.ZERO, BRL));
    assertThrows(IllegalArgumentException.class,
        () -> new Lancamento("L3", "T1", new BigDecimal("-1.00"), BRL));
  }

  @Test
  void rejectEntryWithoutCurrency() {
    assertThrows(IllegalArgumentException.class,
        () -> new Lancamento("L4", "T1", new BigDecimal("1.00"), null));
  }

  @Test
  void rejectDivergenceWithDifferentCurrencies() {
    var transaction = new Transacao("B7", TipoTransacao.DEPOSITO, new BigDecimal("10.00"), BRL);
    var entry = new Lancamento("L5", "B7", new BigDecimal("10.00"), JPY);

    var exception = assertThrows(IllegalArgumentException.class,
        () -> new Divergencia(transaction, entry));

    assertEquals("As moedas devem ser iguais", exception.getMessage());
  }
}
