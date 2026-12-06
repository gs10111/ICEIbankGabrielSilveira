package br.pucminas.iceibank.transacao;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public final class MensagemDpc {
    private MensagemDpc() {
    }

    public record Preparar(@NotBlank String txId, @NotNull @Valid Operacao operacao, @NotNull Integer coordenador,
                           List<Integer> vetorEnvio) { }

    public record RespostaVoto(Voto voto, String motivo, List<Integer> vetorEnvio) { }

    public record Decidir(@NotBlank String txId, @NotNull Decisao decisao, @NotNull Integer coordenador,
                          List<Integer> vetorEnvio) { }

    public record Confirmacao(boolean ok, Map<Integer, BigDecimal> saldos, List<Integer> vetorEnvio) { }

    public record Status(String txId, String decisao, String observacao) { }
}
