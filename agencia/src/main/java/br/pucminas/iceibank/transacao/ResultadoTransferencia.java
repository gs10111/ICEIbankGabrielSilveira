package br.pucminas.iceibank.transacao;

import java.math.BigDecimal;
import java.util.List;

public record ResultadoTransferencia(
        String txId,
        Decisao resultado,
        int coordenador,
        String mensagem,
        String erro,
        List<String> motivos,
        List<Integer> pendentesDeConfirmacao,
        int idOrigem,
        int idDestino,
        BigDecimal valor,
        BigDecimal saldoOrigem,
        boolean reenvio) {
}
