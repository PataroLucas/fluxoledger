package app;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Reader for the new complete-snapshot reconciliation inputs; the legacy reader stays strict. */
final class LeitorLote {
  static final int MAX_BYTES = 10 * 1024 * 1024;
  static final int MAX_ROWS = 10_000;
  private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9._-]{1,80}");
  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
      .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .setNodeFactory(JsonNodeFactory.withExactBigDecimals(true));

  private LeitorLote() {}

  static List<LinhaLote> ler(Path path, LadoLote lado) throws IOException {
    if (!Files.isRegularFile(path)) throw new IOException("Entrada deve ser um arquivo regular");
    long bytes = Files.size(path);
    if (bytes > MAX_BYTES) throw new IOException("Arquivo excede o limite de 10 MiB");
    String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
    List<LinhaLote> rows = name.endsWith(".csv") ? csv(path, lado) : name.endsWith(".json") ? json(path, lado)
        : throwUnsupported();
    if (rows.size() > MAX_ROWS) throw new IOException("Arquivo excede 10000 registros");
    return List.copyOf(rows);
  }

  private static List<LinhaLote> throwUnsupported() throws IOException { throw new IOException("Formato esperado: CSV ou JSON"); }

  private static List<LinhaLote> csv(Path path, LadoLote side) throws IOException {
    List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
    String expected = side == LadoLote.EXTERNAL ? "id,type,value,currency,date,reference"
        : "id,type,value,currency,date,reference,transacaoId";
    if (lines.isEmpty() || !lines.get(0).equals(expected)) throw new IOException("Cabeçalho CSV inválido");
    List<LinhaLote> rows = new ArrayList<>();
    for (int index = 1; index < lines.size(); index++) {
      String line = lines.get(index);
      if (line.isBlank()) continue;
      int position = index + 1;
      String[] fields = line.split(",", -1);
      int expectedCount = side == LadoLote.EXTERNAL ? 6 : 7;
      if (fields.length != expectedCount) {
        rows.add(invalid(side, position, fields.length > 0 ? clean(fields[0]) : null, "COLUMN_COUNT"));
        continue;
      }
      String id = clean(fields[0]), type = clean(fields[1]), value = clean(fields[2]);
      String currency = clean(fields[3]), date = clean(fields[4]), reference = optional(fields[5]);
      String transacaoId = side == LadoLote.INTERNAL ? optional(fields[6]) : null;
      rows.add(parse(side, position, id, transacaoId, reference, date, type, value, currency));
    }
    return rows;
  }

  private static List<LinhaLote> json(Path path, LadoLote side) throws IOException {
    JsonNode root;
    try { root = JSON.readTree(Files.readAllBytes(path)); }
    catch (RuntimeException exception) { throw new IOException("JSON inválido", exception); }
    String envelope = side == LadoLote.EXTERNAL ? "transacao" : "lancamento";
    JsonNode array = root == null ? null : root.get(envelope);
    if (root == null || !root.isObject() || array == null || !array.isArray()) {
      throw new IOException("JSON deve conter array '" + envelope + "'");
    }
    if (array.size() > MAX_ROWS) throw new IOException("Arquivo excede 10000 registros");
    List<LinhaLote> rows = new ArrayList<>(array.size());
    for (int index = 0; index < array.size(); index++) {
      JsonNode item = array.get(index);
      int position = index + 1;
      if (!item.isObject()) { rows.add(invalid(side, position, null, "ROW_NOT_OBJECT")); continue; }
      rows.add(parse(side, position, text(item, "id"), side == LadoLote.INTERNAL ? text(item, "transacaoId") : null,
          text(item, "reference"), text(item, "date"), text(item, "type"), decimal(item, "value"), text(item, "currency")));
    }
    return rows;
  }

  private static String decimal(JsonNode item, String key) {
    JsonNode value = item.get(key);
    return value != null && value.isNumber() ? value.decimalValue().toString() : text(item, key);
  }
  private static String text(JsonNode item, String key) {
    JsonNode value = item.get(key);
    return value == null || value.isNull() || !value.isValueNode() ? null : value.asText();
  }
  private static String clean(String value) { return value == null ? null : value.trim(); }
  private static String optional(String value) { String cleaned = clean(value); return cleaned == null || cleaned.isEmpty() ? null : cleaned; }

  private static LinhaLote parse(LadoLote side, int position, String id, String linkedId, String reference,
                                 String dateText, String typeText, String valueText, String currencyText) {
    id = optional(id); linkedId = optional(linkedId); reference = optional(reference);
    try {
      checkId(id, "id");
      if (linkedId != null) checkId(linkedId, "transacaoId");
      if (reference != null) checkId(reference, "reference");
      TipoTransacao type = TipoTransacao.fromJson(typeText);
      Currency currency = Currency.getInstance(required(currencyText, "currency").toUpperCase(Locale.ROOT));
      int scale = currency.getDefaultFractionDigits();
      if (scale < 0) throw new IllegalArgumentException("UNSUPPORTED_CURRENCY_SCALE");
      BigDecimal amount = new BigDecimal(required(valueText, "value"));
      if (amount.signum() <= 0) throw new IllegalArgumentException("VALUE_NOT_POSITIVE");
      if ((long) amount.precision() - amount.scale() + scale > 18) throw new IllegalArgumentException("VALUE_OVERFLOW");
      if (amount.stripTrailingZeros().scale() > scale) throw new IllegalArgumentException("EXCESS_DECIMAL_SCALE");
      amount = amount.setScale(scale, RoundingMode.UNNECESSARY);
      if (amount.precision() > 18) throw new IllegalArgumentException("VALUE_OVERFLOW");
      LocalDate date = LocalDate.parse(required(dateText, "date"));
      return new LinhaLote(side, position, id, linkedId, reference, date, type, amount, currency, null);
    } catch (DateTimeParseException exception) { return invalid(side, position, id, "INVALID_DATE"); }
    catch (RuntimeException exception) {
      String code = exception.getMessage();
      if (code == null || code.isBlank()) code = "INVALID_FIELD";
      return invalid(side, position, id, code);
    }
  }

  private static String required(String value, String field) {
    String result = optional(value);
    if (result == null) throw new IllegalArgumentException("MISSING_" + field.toUpperCase(Locale.ROOT));
    return result;
  }
  private static void checkId(String value, String field) {
    if (value == null || !IDENTIFIER.matcher(value).matches()) throw new IllegalArgumentException("INVALID_" + field.toUpperCase(Locale.ROOT));
  }
  private static LinhaLote invalid(LadoLote side, int position, String id, String code) {
    return new LinhaLote(side, position, id, null, null, null, null, null, null, code);
  }
}
