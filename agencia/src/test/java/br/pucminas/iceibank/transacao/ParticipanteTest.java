package br.pucminas.iceibank.transacao;

import br.pucminas.iceibank.config.AgenciaProperties;
import br.pucminas.iceibank.config.DpcProperties;
import br.pucminas.iceibank.modelo.conta.Conta;
import br.pucminas.iceibank.modelo.evento.Evento;
import br.pucminas.iceibank.modelo.particao.Particionador;
import br.pucminas.iceibank.modelo.relogio.RelogioVetorial;
import br.pucminas.iceibank.repositorio.EstadoDuravel;
import br.pucminas.iceibank.repositorio.RegistroDeEventos;
import br.pucminas.iceibank.seguranca.SegurancaProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ParticipanteTest {
    private static final int COORDENADOR = 2;

    @TempDir
    Path pasta;

    private AgenciaProperties propriedades;
    private EstadoDuravel estado;
    private RegistroDeEventos registro;
    private CoordenadorRemotoFalso coordenadorRemoto;
    private Participante participante;

    @BeforeEach
    void montar() {
        propriedades = new AgenciaProperties(0, 3,
                List.of("http://localhost:4016", "http://localhost:4017", "http://localhost:4018"), pasta.toString());
        estado = new EstadoDuravel(propriedades);
        registro = new RegistroDeEventos(propriedades);
        coordenadorRemoto = new CoordenadorRemotoFalso(propriedades);
        participante = new Participante(propriedades, new Particionador(3), estado, new RelogioVetorial(0, 3),
                registro, coordenadorRemoto, new InjetorDeFalhas(propriedades, dpc()));
        estado.inserir(new Conta(0, "Ana", new BigDecimal("100.00")));
        estado.inserir(new Conta(3, "Caio", new BigDecimal("20.00")));
    }

    private static DpcProperties dpc() {
        return new DpcProperties(200, 3000, 15000, "", false);
    }

    private MensagemDpc.Preparar preparar(String txId, Operacao.Tipo tipo, int idConta, String valor) {
        return new MensagemDpc.Preparar(txId, new Operacao(tipo, idConta, new BigDecimal(valor)), COORDENADOR,
                List.of(0, 0, 1));
    }

    private MensagemDpc.Decidir decidir(String txId, Decisao decisao) {
        return decidirDe(COORDENADOR, txId, decisao);
    }

    private MensagemDpc.Decidir decidirDe(int coordenador, String txId, Decisao decisao) {
        return new MensagemDpc.Decidir(txId, decisao, coordenador, List.of(0, 0, 2));
    }

    private Conta conta(int id) {
        return estado.buscar(id).orElseThrow();
    }

    private List<String> tiposDeEvento() {
        return registro.ultimos(100).stream().map(Evento::tipo).toList();
    }

    @Nested
    @DisplayName("fase 1: votacao")
    class Votacao {
        @Test
        @DisplayName("debito com saldo: vota SIM e reserva o valor, sem debitar")
        void debitoComSaldoVotaSimEReserva() {
            MensagemDpc.RespostaVoto voto = participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "30.00"));

            assertThat(voto.voto()).isEqualTo(Voto.SIM);
            assertThat(conta(0).saldo()).isEqualByComparingTo("100.00");
            assertThat(conta(0).reservado()).isEqualByComparingTo("30.00");
            assertThat(tiposDeEvento()).contains("2PC_VOTO_SIM");
        }

        @Test
        @DisplayName("a promessa esta no disco quando o SIM sai: outro processo le PREPARADO e a reserva")
        void promessaDuravelAntesDeResponder() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "30.00"));

            EstadoDuravel lidoDoDisco = new EstadoDuravel(propriedades);
            assertThat(lidoDoDisco.participacoes().get("tx-1:DEBITO").estado())
                    .isEqualTo(Participacao.Estado.PREPARADO);
            assertThat(lidoDoDisco.buscar(0).orElseThrow().reservado()).isEqualByComparingTo("30.00");
        }

        @Test
        @DisplayName("debito sem saldo disponivel: vota NAO, com motivo, e nao reserva nada")
        void debitoSemSaldoVotaNao() {
            MensagemDpc.RespostaVoto voto = participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "500.00"));

            assertThat(voto.voto()).isEqualTo(Voto.NAO);
            assertThat(voto.motivo()).containsIgnoringCase("saldo insuficiente");
            assertThat(conta(0).reservado()).isEqualByComparingTo("0.00");
            assertThat(estado.participacoes().get("tx-1:DEBITO").estado()).isEqualTo(Participacao.Estado.ABORTADO);
        }

        @Test
        @DisplayName("dinheiro ja reservado por outra transacao nao pode ser prometido de novo")
        void reservaImpedeDuplaPromessa() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "80.00"));

            MensagemDpc.RespostaVoto segunda = participante.preparar(preparar("tx-2", Operacao.Tipo.DEBITO, 0, "30.00"));

            assertThat(segunda.voto()).isEqualTo(Voto.NAO);
            assertThat(conta(0).reservado()).isEqualByComparingTo("80.00");
        }

        @Test
        @DisplayName("conta que nao existe nesta agencia: vota NAO")
        void contaInexistenteVotaNao() {
            MensagemDpc.RespostaVoto voto = participante.preparar(preparar("tx-1", Operacao.Tipo.CREDITO, 99, "10.00"));

            assertThat(voto.voto()).isEqualTo(Voto.NAO);
            assertThat(voto.motivo()).containsIgnoringCase("nao encontrada");
        }

        @Test
        @DisplayName("conta de outra agencia: vota NAO em vez de criar dinheiro numa particao errada")
        void contaDeOutraAgenciaVotaNao() {
            MensagemDpc.RespostaVoto voto = participante.preparar(preparar("tx-1", Operacao.Tipo.CREDITO, 1, "10.00"));

            assertThat(voto.voto()).isEqualTo(Voto.NAO);
        }

        @Test
        @DisplayName("pergunta repetida devolve o mesmo voto e nao reserva duas vezes")
        void preparoIdempotente() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "30.00"));

            MensagemDpc.RespostaVoto repetido = participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "30.00"));

            assertThat(repetido.voto()).isEqualTo(Voto.SIM);
            assertThat(conta(0).reservado()).isEqualByComparingTo("30.00");
        }
    }

    @Nested
    @DisplayName("fase 2: decisao")
    class DecisaoDoCoordenador {
        @Test
        @DisplayName("COMMIT de um debito: o saldo cai e a reserva some")
        void commitDeDebito() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "30.00"));

            MensagemDpc.Confirmacao confirmacao = participante.decidir(decidir("tx-1", Decisao.COMMIT));

            assertThat(confirmacao.ok()).isTrue();
            assertThat(confirmacao.saldos().get(0)).isEqualByComparingTo("70.00");
            assertThat(conta(0).saldo()).isEqualByComparingTo("70.00");
            assertThat(conta(0).reservado()).isEqualByComparingTo("0.00");
            assertThat(estado.participacoes().get("tx-1:DEBITO").estado()).isEqualTo(Participacao.Estado.COMMITADO);
        }

        @Test
        @DisplayName("a mesma decisao entregue duas vezes nao debita duas vezes")
        void decisaoIdempotente() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "30.00"));

            participante.decidir(decidir("tx-1", Decisao.COMMIT));
            participante.decidir(decidir("tx-1", Decisao.COMMIT));

            assertThat(conta(0).saldo()).isEqualByComparingTo("70.00");
        }

        @Test
        @DisplayName("ABORT libera a reserva e nao mexe no saldo")
        void abortLiberaReserva() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "30.00"));

            participante.decidir(decidir("tx-1", Decisao.ABORT));

            assertThat(conta(0).saldo()).isEqualByComparingTo("100.00");
            assertThat(conta(0).disponivel()).isEqualByComparingTo("100.00");
        }

        @Test
        @DisplayName("COMMIT de um credito soma ao saldo; ABORT de um credito nao muda nada")
        void credito() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.CREDITO, 3, "15.00"));
            participante.preparar(preparar("tx-2", Operacao.Tipo.CREDITO, 3, "50.00"));

            participante.decidir(decidir("tx-1", Decisao.COMMIT));
            participante.decidir(decidir("tx-2", Decisao.ABORT));

            assertThat(conta(3).saldo()).isEqualByComparingTo("35.00");
        }

        @Test
        @DisplayName("transferencia entre contas da mesma agencia: participa duas vezes e aplica as duas")
        void mesmaAgenciaParticipaDuasVezes() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "40.00"));
            participante.preparar(preparar("tx-1", Operacao.Tipo.CREDITO, 3, "40.00"));

            participante.decidir(decidir("tx-1", Decisao.COMMIT));

            assertThat(conta(0).saldo()).isEqualByComparingTo("60.00");
            assertThat(conta(3).saldo()).isEqualByComparingTo("60.00");
        }

        @Test
        @DisplayName("ABORT de transacao desconhecida e aceito; COMMIT de transacao desconhecida e recusado")
        void transacaoDesconhecida() {
            assertThat(participante.decidir(decidir("tx-x", Decisao.ABORT)).ok()).isTrue();
            assertThrows(TransacaoDesconhecidaException.class,
                    () -> participante.decidir(decidir("tx-x", Decisao.COMMIT)));
        }

        @Test
        @DisplayName("ABORT de quem votou NAO nao libera reserva que nunca existiu")
        void abortDeQuemVotouNao() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "80.00"));
            participante.preparar(preparar("tx-2", Operacao.Tipo.DEBITO, 0, "50.00"));

            participante.decidir(decidir("tx-2", Decisao.ABORT));

            assertThat(conta(0).reservado()).isEqualByComparingTo("80.00");
        }
    }

    @Nested
    @DisplayName("a transacao pertence a coordenadora que pediu o primeiro voto")
    class DonaDaTransacao {
        @Test
        @DisplayName("outra coordenadora pede voto para o mesmo txId: NAO com o motivo, e a promessa da primeira fica intacta")
        void outraCoordenadoraRecebeNao() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "30.00"));

            MensagemDpc.RespostaVoto voto = participante.preparar(new MensagemDpc.Preparar("tx-1",
                    new Operacao(Operacao.Tipo.DEBITO, 0, new BigDecimal("30.00")), 1, List.of(0, 1, 0)));

            assertThat(voto.voto()).isEqualTo(Voto.NAO);
            assertThat(voto.motivo()).contains("coordenadora " + COORDENADOR);
            assertThat(conta(0).reservado()).isEqualByComparingTo("30.00");
            assertThat(estado.participacoes().get("tx-1:DEBITO").coordenador()).isEqualTo(COORDENADOR);
        }

        @Test
        @DisplayName("o credito do mesmo txId tambem e recusado se a promessa e de outra coordenadora")
        void outroTipoDoMesmoTxIdTambemRecusado() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "30.00"));

            MensagemDpc.RespostaVoto voto = participante.preparar(new MensagemDpc.Preparar("tx-1",
                    new Operacao(Operacao.Tipo.CREDITO, 3, new BigDecimal("30.00")), 1, List.of(0, 1, 0)));

            assertThat(voto.voto()).isEqualTo(Voto.NAO);
            assertThat(estado.participacoes()).doesNotContainKey("tx-1:CREDITO");
        }

        @Test
        @DisplayName("ABORT de outra coordenadora e aceito sem liberar a reserva prometida a primeira")
        void abortDeOutraNaoLibera() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "30.00"));

            assertThat(participante.decidir(decidirDe(1, "tx-1", Decisao.ABORT)).ok()).isTrue();

            assertThat(conta(0).reservado()).isEqualByComparingTo("30.00");
            assertThat(estado.participacoes().get("tx-1:DEBITO").estado()).isEqualTo(Participacao.Estado.PREPARADO);
        }

        @Test
        @DisplayName("COMMIT de outra coordenadora e recusado: so a dona decide")
        void commitDeOutraRecusado() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "30.00"));

            assertThrows(TransacaoDesconhecidaException.class,
                    () -> participante.decidir(decidirDe(1, "tx-1", Decisao.COMMIT)));
            assertThat(conta(0).saldo()).isEqualByComparingTo("100.00");
        }
    }

    @Nested
    @DisplayName("em duvida: votou SIM e a decisao nao chegou")
    class EmDuvida {
        @Test
        @DisplayName("pergunta ao coordenador e aplica a decisao que ele informar")
        void resolvePorConsulta() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "30.00"));
            coordenadorRemoto.decisao = "COMMIT";

            participante.resolverEmDuvida();

            assertThat(conta(0).saldo()).isEqualByComparingTo("70.00");
            assertThat(tiposDeEvento()).contains("2PC_RESOLVIDA_POR_CONSULTA");
        }

        @Test
        @DisplayName("coordenador fora do ar: nao decide sozinho, mantem a reserva e avisa o bloqueio uma vez")
        void bloqueadoSemCoordenador() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "30.00"));
            coordenadorRemoto.foraDoAr = true;

            participante.resolverEmDuvida();
            participante.resolverEmDuvida();

            assertThat(conta(0).reservado()).isEqualByComparingTo("30.00");
            assertThat(estado.participacoes().get("tx-1:DEBITO").estado()).isEqualTo(Participacao.Estado.PREPARADO);
            assertThat(tiposDeEvento().stream().filter("2PC_BLOQUEADA_AGUARDANDO_COORDENADOR"::equals)).hasSize(1);
        }

        @Test
        @DisplayName("coordenador ainda decidindo: espera, sem aplicar nada")
        void coordenadorAindaDecidindo() {
            participante.preparar(preparar("tx-1", Operacao.Tipo.DEBITO, 0, "30.00"));
            coordenadorRemoto.decisao = "EM_ANDAMENTO";

            participante.resolverEmDuvida();

            assertThat(conta(0).reservado()).isEqualByComparingTo("30.00");
        }
    }

    static class CoordenadorRemotoFalso extends MensageiroDpc {
        String decisao = "ABORT";
        boolean foraDoAr = false;

        CoordenadorRemotoFalso(AgenciaProperties agencias) {
            super(agencias, new SegurancaProperties("x".repeat(32), 900, "t"), dpc());
        }

        @Override
        public MensagemDpc.Status consultarStatus(int agencia, String txId) {
            if (foraDoAr) {
                throw new org.springframework.web.client.ResourceAccessException("Connection refused");
            }
            return new MensagemDpc.Status(txId, decisao, null);
        }
    }
}
