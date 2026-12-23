package app;

import com.fasterxml.jackson.annotation.JsonCreator;

enum TipoTransacao {
  SAQUE,
  DEPOSITO;

  @JsonCreator
  public static TipoTransacao fromJson(String valor) {
    if (valor == null || valor.isBlank()) {
      throw new IllegalArgumentException("type é obrigatório e deve ser SAQUE ou DEPOSITO");
    }
    try {
      return TipoTransacao.valueOf(valor.trim().toUpperCase());
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "type inválido: '" + valor + "'. Valores permitidos: SAQUE ou DEPOSITO", e);
    }
  }
}
