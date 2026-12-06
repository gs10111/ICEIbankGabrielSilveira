package br.pucminas.iceibank.transacao;

import java.math.BigDecimal;
import java.util.List;

public record Coordenacao(String txId, Estado estado, Decisao decisao, List<Membro> participantes,
                          boolean comprovantePublicado) {
    public enum Estado { PREPARANDO, DECIDIDA, CONCLUIDA }

    public Coordenacao(String txId, Estado estado, Decisao decisao, List<Membro> participantes) {
        this(txId, estado, decisao, participantes, false);
    }

    public record Membro(int agencia, Operacao operacao, Voto voto, String motivo, boolean confirmou,
                         BigDecimal saldoAposDecisao) {
        public Membro comVoto(Voto novo, String porque) {
            return new Membro(agencia, operacao, novo, porque, confirmou, saldoAposDecisao);
        }

        public Membro confirmado(BigDecimal saldo) {
            return new Membro(agencia, operacao, voto, motivo, true, saldo);
        }
    }

    public Coordenacao decidida(Decisao decisao, List<Membro> comVotos) {
        return new Coordenacao(txId, Estado.DECIDIDA, decisao, comVotos, comprovantePublicado);
    }

    public Coordenacao comConfirmacao(Operacao.Tipo tipo, BigDecimal saldo) {
        List<Membro> novos = participantes.stream()
                .map(m -> m.operacao().tipo() == tipo ? m.confirmado(saldo) : m)
                .toList();
        boolean todos = novos.stream().allMatch(Membro::confirmou);
        Estado novoEstado = estado == Estado.DECIDIDA && todos ? Estado.CONCLUIDA : estado;
        return new Coordenacao(txId, novoEstado, decisao, novos, comprovantePublicado);
    }

    public boolean comprovantePendente() {
        return decisao != null && !comprovantePublicado;
    }

    public Coordenacao comComprovantePublicado() {
        return new Coordenacao(txId, estado, decisao, participantes, true);
    }

    public Membro membro(Operacao.Tipo tipo) {
        return participantes.stream().filter(m -> m.operacao().tipo() == tipo).findFirst().orElseThrow();
    }

    public boolean mesmaOperacaoQue(int idOrigem, int idDestino, BigDecimal valor) {
        Operacao debito = membro(Operacao.Tipo.DEBITO).operacao();
        Operacao credito = membro(Operacao.Tipo.CREDITO).operacao();
        return debito.idConta() == idOrigem && credito.idConta() == idDestino && debito.valor().compareTo(valor) == 0;
    }
}
