package br.pucminas.iceibank.modelo.conta;

import java.math.BigDecimal;

public final class Conta {
    private final int id;
    private final String nome;
    private BigDecimal saldo;
    private BigDecimal reservado;

    public Conta(int id, String nome, BigDecimal saldoInicial) {
        this(id, nome, saldoInicial, BigDecimal.ZERO);
    }

    public Conta(int id, String nome, BigDecimal saldo, BigDecimal reservado) {
        this.id = id;
        this.nome = nome;
        this.saldo = saldo;
        this.reservado = reservado == null ? BigDecimal.ZERO : reservado;
    }

    public int id() {
        return id;
    }

    public String nome() {
        return nome;
    }

    public synchronized BigDecimal saldo() {
        return saldo;
    }

    public synchronized BigDecimal reservado() {
        return reservado;
    }

    public synchronized BigDecimal disponivel() {
        return saldo.subtract(reservado);
    }

    public synchronized void depositar(BigDecimal valor) {
        exigirValorPositivo(valor);
        this.saldo = this.saldo.add(valor);
    }

    public synchronized void sacar(BigDecimal valor) {
        exigirValorPositivo(valor);
        exigirDisponivel(valor);
        this.saldo = this.saldo.subtract(valor);
    }

    public synchronized void reservar(BigDecimal valor) {
        exigirValorPositivo(valor);
        exigirDisponivel(valor);
        this.reservado = this.reservado.add(valor);
    }

    public synchronized void efetivarReserva(BigDecimal valor) {
        exigirReservado(valor);
        this.saldo = this.saldo.subtract(valor);
        this.reservado = this.reservado.subtract(valor);
    }

    public synchronized void liberarReserva(BigDecimal valor) {
        exigirReservado(valor);
        this.reservado = this.reservado.subtract(valor);
    }

    private void exigirDisponivel(BigDecimal valor) {
        if (disponivel().compareTo(valor) < 0) {
            throw new SaldoInsuficienteException("saldo insuficiente: disponivel=" + disponivel()
                    + " (saldo=" + saldo + ", reservado=" + reservado + ") valor=" + valor);
        }
    }

    private void exigirReservado(BigDecimal valor) {
        if (reservado.compareTo(valor) < 0) {
            throw new IllegalStateException("conta " + id + " tem " + reservado
                    + " reservado e a operacao pediu " + valor);
        }
    }

    private static void exigirValorPositivo(BigDecimal valor) {
        if (valor.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValorInvalidoException("valor deve ser positivo: " + valor);
        }
    }
}
