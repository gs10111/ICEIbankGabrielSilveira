package br.pucminas.iceibank.repositorio;

import br.pucminas.iceibank.modelo.conta.Conta;
import br.pucminas.iceibank.modelo.conta.SaldoInsuficienteException;
import br.pucminas.iceibank.transacao.Coordenacao;
import br.pucminas.iceibank.transacao.Decisao;
import br.pucminas.iceibank.transacao.Operacao;
import br.pucminas.iceibank.transacao.Participacao;
import br.pucminas.iceibank.transacao.Voto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EstadoDuravelTest {
    @TempDir
    Path pasta;

    private Path arquivo;
    private EstadoDuravel estado;

    @BeforeEach
    void criarEstadoVazio() {
        arquivo = pasta.resolve("estado-agencia-0.json");
        estado = new EstadoDuravel(arquivo);
    }

    @Test
    @DisplayName("conta inserida pode ser buscada pelo id")
    void insereEBusca() {
        estado.inserir(new Conta(3, "Ana", new BigDecimal("100.00")));

        assertThat(estado.buscar(3)).isPresent();
        assertThat(estado.buscar(3).get().nome()).isEqualTo("Ana");
        assertThat(estado.existe(3)).isTrue();
        assertThat(estado.buscar(99)).isEmpty();
    }

    @Test
    @DisplayName("um novo processo lendo o mesmo arquivo enxerga as contas, o saldo e a reserva")
    void sobreviveAoReinicio() {
        estado.inserir(new Conta(0, "Ana", new BigDecimal("100.00")));
        Conta ana = estado.buscar(0).orElseThrow();
        estado.alterar(() -> {
            ana.depositar(new BigDecimal("50.00"));
            ana.reservar(new BigDecimal("30.00"));
        });

        EstadoDuravel depoisDoReinicio = new EstadoDuravel(arquivo);

        Conta lida = depoisDoReinicio.buscar(0).orElseThrow();
        assertThat(lida.saldo()).isEqualByComparingTo("150.00");
        assertThat(lida.reservado()).isEqualByComparingTo("30.00");
        assertThat(lida.nome()).isEqualTo("Ana");
    }

    @Test
    @DisplayName("credencial cifrada tambem sobrevive ao reinicio")
    void credencialSobreviveAoReinicio() {
        estado.gravarCredencial(0, "$2a$10$cifrada");

        assertThat(new EstadoDuravel(arquivo).credencialDe(0)).contains("$2a$10$cifrada");
    }

    @Test
    @DisplayName("mudanca que falha no meio nao chega ao disco")
    void mudancaQueFalhaNaoEhGravada() {
        estado.inserir(new Conta(0, "Ana", new BigDecimal("100.00")));
        Conta ana = estado.buscar(0).orElseThrow();

        assertThrows(SaldoInsuficienteException.class,
                () -> estado.alterar(() -> ana.sacar(new BigDecimal("500.00"))));

        assertThat(new EstadoDuravel(arquivo).buscar(0).orElseThrow().saldo()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("a gravacao troca o arquivo inteiro e nao deixa o temporario para tras")
    void naoDeixaTemporario() throws Exception {
        estado.inserir(new Conta(0, "Ana", new BigDecimal("100.00")));

        assertThat(arquivo).exists();
        assertThat(Files.exists(Path.of(arquivo + ".tmp"))).isFalse();
    }

    @Test
    @DisplayName("um temporario pela metade, de uma queda durante a escrita, e ignorado na leitura")
    void temporarioPelaMetadeEhIgnorado() throws Exception {
        estado.inserir(new Conta(0, "Ana", new BigDecimal("100.00")));
        Files.writeString(Path.of(arquivo + ".tmp"), "{\"contas\":[{\"id\":0,\"no");

        EstadoDuravel depoisDaQueda = new EstadoDuravel(arquivo);

        assertThat(depoisDaQueda.buscar(0).orElseThrow().saldo()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("a promessa do participante e a reserva sao gravadas juntas e voltam juntas")
    void participacaoEReservaSobrevivemJuntas() {
        estado.inserir(new Conta(0, "Ana", new BigDecimal("100.00")));
        Conta ana = estado.buscar(0).orElseThrow();
        Operacao debito = new Operacao(Operacao.Tipo.DEBITO, 0, new BigDecimal("40.00"));
        Participacao promessa = new Participacao("tx-1", 2, debito, Participacao.Estado.PREPARADO, null);

        estado.alterar(() -> {
            ana.reservar(debito.valor());
            estado.participacoes().put(promessa.chave(), promessa);
        });

        EstadoDuravel depois = new EstadoDuravel(arquivo);
        assertThat(depois.participacoes().get("tx-1:DEBITO")).isEqualTo(promessa);
        assertThat(depois.buscar(0).orElseThrow().reservado()).isEqualByComparingTo("40.00");
    }

    @Test
    @DisplayName("a decisao do coordenador sobrevive ao reinicio")
    void coordenacaoSobreviveAoReinicio() {
        Coordenacao.Membro membro = new Coordenacao.Membro(0,
                new Operacao(Operacao.Tipo.DEBITO, 0, new BigDecimal("10.00")), Voto.SIM, null, false, null);
        Coordenacao decidida = new Coordenacao("tx-9", Coordenacao.Estado.DECIDIDA, Decisao.COMMIT, List.of(membro));

        estado.alterar(() -> estado.coordenacoes().put("tx-9", decidida));

        assertThat(new EstadoDuravel(arquivo).coordenacoes().get("tx-9")).isEqualTo(decidida);
    }
}
