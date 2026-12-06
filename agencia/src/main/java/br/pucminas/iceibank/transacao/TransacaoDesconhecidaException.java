package br.pucminas.iceibank.transacao;

public class TransacaoDesconhecidaException extends RuntimeException {
    public TransacaoDesconhecidaException(String mensagem) {
        super(mensagem);
    }
}
