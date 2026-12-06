package br.pucminas.iceibank.transacao;

public record Participacao(String txId, int coordenador, Operacao operacao, Estado estado, String motivo) {
    public enum Estado { PREPARADO, COMMITADO, ABORTADO }

    public static String chave(String txId, Operacao.Tipo tipo) {
        return txId + ":" + tipo;
    }

    public String chave() {
        return chave(txId, operacao.tipo());
    }

    public Participacao com(Estado novo) {
        return new Participacao(txId, coordenador, operacao, novo, motivo);
    }
}
