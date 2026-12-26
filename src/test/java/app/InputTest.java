package app;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class InputTest {
  @Test void preservesExactJsonAmountsAndRejectsExtraContent(@org.junit.jupiter.api.io.TempDir Path directory) throws Exception {
    Path json = directory.resolve("exact.json");
    String input = """
        {"transacao":[
          {"id":"T1","type":"DEPOSITO","value":1234567890123456.78,"currency":"BRL","date":"2026-12-01"},
          {"id":"T2","type":"DEPOSITO","value":1.00000000000000001,"currency":"BRL","date":"2026-12-01"}
        ]}
        """;
    Files.writeString(json, input);
    var rows = LeitorLote.ler(json, LadoLote.EXTERNAL);
    assertEquals("1234567890123456.78", rows.get(0).valor().toPlainString());
    assertEquals("EXCESS_DECIMAL_SCALE", rows.get(1).erro());
    Files.writeString(json, input + "{}");
    assertThrows(java.io.IOException.class, () -> LeitorLote.ler(json, LadoLote.EXTERNAL));
  }

  @Test void readsExternalCsvAndInternalJsonWithPhysicalPositions() throws Exception {
    Path csv = Files.createTempFile("external", ".csv");
    Path json = Files.createTempFile("internal", ".json");
    try {
      Files.writeString(csv, "id,type,value,currency,date,reference\nX1,DEPOSITO,100.00,BRL,2026-12-01,R1\nX2,SAQUE,0,BRL,2026-12-02,R2\n");
      Files.writeString(json, "{\"lancamento\":[{\"id\":\"I1\",\"transacaoId\":\"X1\",\"type\":\"DEPOSITO\",\"value\":100,\"currency\":\"BRL\",\"date\":\"2026-12-01\",\"reference\":\"R1\"}]}");
      var external = LeitorLote.ler(csv, LadoLote.EXTERNAL);
      var internal = LeitorLote.ler(json, LadoLote.INTERNAL);
      assertEquals(2, external.size());
      assertTrue(external.get(0).valida());
      assertEquals(3, external.get(1).posicao());
      assertFalse(external.get(1).valida());
      assertEquals("X1", internal.get(0).transacaoId());
      assertEquals("100.00", internal.get(0).valor().toPlainString());
    } finally { Files.deleteIfExists(csv); Files.deleteIfExists(json); }
  }

  @Test void supportsCurrencyScalesWithoutRoundingAndRejectsMalformedStructure() throws Exception {
    Path json = Files.createTempFile("amounts", ".json");
    try {
      Files.writeString(json, "{\"transacao\":[{\"id\":\"J1\",\"type\":\"DEPOSITO\",\"value\":100,\"currency\":\"JPY\",\"date\":\"2026-12-01\"},{\"id\":\"K1\",\"type\":\"DEPOSITO\",\"value\":1.234,\"currency\":\"KWD\",\"date\":\"2026-12-01\"},{\"id\":\"B1\",\"type\":\"DEPOSITO\",\"value\":1.2345,\"currency\":\"BRL\",\"date\":\"2026-12-01\"}]}");
      var rows = LeitorLote.ler(json, LadoLote.EXTERNAL);
      assertEquals(3, rows.size());
      assertTrue(rows.get(0).valida());
      assertTrue(rows.get(1).valida());
      assertFalse(rows.get(2).valida());
      Files.writeString(json, "{broken");
      assertThrows(java.io.IOException.class, () -> LeitorLote.ler(json, LadoLote.EXTERNAL));
    } finally { Files.deleteIfExists(json); }
  }

  @Test void rejectsWhitespaceAroundCsvHeader() throws Exception {
    Path csv = Files.createTempFile("header", ".csv");
    try {
      Files.writeString(csv, " id,type,value,currency,date,reference\n");
      assertThrows(java.io.IOException.class, () -> LeitorLote.ler(csv, LadoLote.EXTERNAL));
    } finally { Files.deleteIfExists(csv); }
  }
}
