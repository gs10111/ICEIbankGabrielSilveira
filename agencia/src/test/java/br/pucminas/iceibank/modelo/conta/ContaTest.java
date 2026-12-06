package br.pucminas.iceibank.modelo.conta;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

class ContaTest {
    private Conta conta;

    @BeforeEach
    void criarContaComCemReais() {
        conta = new Conta(0, "Ana", new BigDecimal("100.00"));
    }

    @Test
    @DisplayName("saque diminui o saldo pelo valor sacado")
    void saqueDiminuiSaldo() {
        conta.sacar(new BigDecimal("30.00"));

        assertThat(conta.saldo()).isEqualByComparingTo("70.00");
    }

    @Test
    @DisplayName("ao tentar sacar um valor maior do que o saldo lancar excessao")
    void lancarSaldoInsuficienteException() {
        assertThrows(SaldoInsuficienteException.class, () -> conta.sacar(new BigDecimal("150.00")));

    }

    @Test
    @DisplayName("sacar exatamente o saldo e permitido e zera a conta")
    void saqueDoSaldoTotalZeraAConta() {
        conta.sacar(new BigDecimal("100.00"));

        assertThat(conta.saldo()).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("sacar valor zero ou negativo e rejeitado")
    void saqueDeValorInvalidoEhRejeitado() {
        assertThrows(ValorInvalidoException.class, () -> conta.sacar(BigDecimal.ZERO));
        assertThrows(ValorInvalidoException.class, () -> conta.sacar(new BigDecimal("-50.00")));
    }

    @Test
    @DisplayName("deposito aumenta o saldo pelo valor depositado")
    void depositoAumentaSaldo() {
        conta.depositar(new BigDecimal("25.50"));

        assertThat(conta.saldo()).isEqualByComparingTo("125.50");
    }

    @Test
    @DisplayName("deposito de valor zero ou negativo e rejeitado")
    void depositoDeValorInvalidoEhRejeitado() {
        assertThrows(ValorInvalidoException.class, () -> conta.depositar(BigDecimal.ZERO));
        assertThrows(ValorInvalidoException.class, () -> conta.depositar(new BigDecimal("-10.00")));
    }

    @Test
    @DisplayName("cem depositos simultaneos somam os cem: nenhuma escrita se perde")
    void depositoEhSeguroSobConcorrencia() throws InterruptedException {
        int totalThreads = 100;
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch largada = new CountDownLatch(1);
        CountDownLatch chegada = new CountDownLatch(totalThreads);

        for (int i = 0; i < totalThreads; i++) {
            pool.submit(() -> {
                try {
                    largada.await();
                    conta.depositar(BigDecimal.ONE);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    chegada.countDown();
                }
            });
        }

        largada.countDown();
        chegada.await();
        pool.shutdown();

        assertThat(conta.saldo())
                .as("depositos perdidos: o saldo nao e thread-safe")
                .isEqualByComparingTo("200.00");
    }

    @Test
    @DisplayName("cem saques simultaneos de conta com cinquenta: cinquenta passam, saldo nunca fica negativo")
    void saqueNaoDeixaSaldoNegativoSobConcorrencia() throws InterruptedException {
        Conta comCinquenta = new Conta(1, "Bruno", new BigDecimal("50.00"));
        int totalThreads = 100;
        AtomicInteger aceitos = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch largada = new CountDownLatch(1);
        CountDownLatch chegada = new CountDownLatch(totalThreads);

        for (int i = 0; i < totalThreads; i++) {
            pool.submit(() -> {
                try {
                    largada.await();
                    comCinquenta.sacar(BigDecimal.ONE);
                    aceitos.incrementAndGet();
                } catch (SaldoInsuficienteException esperado) {
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    chegada.countDown();
                }
            });
        }

        largada.countDown();
        chegada.await();
        pool.shutdown();

        assertThat(aceitos.get())
                .as("saques a mais foram aceitos: o check-then-act nao e atomico")
                .isEqualTo(50);
        assertThat(comCinquenta.saldo())
                .as("saldo negativo: o invariante de Conta foi violado")
                .isEqualByComparingTo("0.00");
    }


    @Test
    @DisplayName("reservar trava o valor: o saldo nao muda, mas o disponivel cai")
    void reservarTravaOValor() {
        conta.reservar(new BigDecimal("30.00"));

        assertThat(conta.saldo()).isEqualByComparingTo("100.00");
        assertThat(conta.reservado()).isEqualByComparingTo("30.00");
        assertThat(conta.disponivel()).isEqualByComparingTo("70.00");
    }

    @Test
    @DisplayName("reservar mais do que o disponivel e recusado e nao reserva nada")
    void reservaAlemDoDisponivelEhRecusada() {
        conta.reservar(new BigDecimal("80.00"));

        assertThrows(SaldoInsuficienteException.class, () -> conta.reservar(new BigDecimal("30.00")));
        assertThat(conta.reservado()).isEqualByComparingTo("80.00");
    }

    @Test
    @DisplayName("saque respeita o disponivel: dinheiro reservado nao pode ser sacado")
    void saqueNaoAlcancaODinheiroReservado() {
        conta.reservar(new BigDecimal("80.00"));

        assertThrows(SaldoInsuficienteException.class, () -> conta.sacar(new BigDecimal("30.00")));
        assertThat(conta.saldo()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("efetivar a reserva debita o saldo e consome a reserva")
    void efetivarReservaDebita() {
        conta.reservar(new BigDecimal("30.00"));

        conta.efetivarReserva(new BigDecimal("30.00"));

        assertThat(conta.saldo()).isEqualByComparingTo("70.00");
        assertThat(conta.reservado()).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("liberar a reserva devolve o disponivel sem mexer no saldo")
    void liberarReservaDevolveODisponivel() {
        conta.reservar(new BigDecimal("30.00"));

        conta.liberarReserva(new BigDecimal("30.00"));

        assertThat(conta.saldo()).isEqualByComparingTo("100.00");
        assertThat(conta.disponivel()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("liberar mais do que esta reservado e erro de programa, nao de cliente")
    void liberarAlemDoReservadoEhErro() {
        conta.reservar(new BigDecimal("10.00"));

        assertThrows(IllegalStateException.class, () -> conta.liberarReserva(new BigDecimal("20.00")));
        assertThrows(IllegalStateException.class, () -> conta.efetivarReserva(new BigDecimal("20.00")));
        assertThat(conta.reservado()).isEqualByComparingTo("10.00");
    }
}
