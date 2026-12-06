package br.pucminas.iceibank.transacao;

import java.math.BigDecimal;

public record Operacao(Tipo tipo, int idConta, BigDecimal valor) {
    public enum Tipo { DEBITO, CREDITO }
}
