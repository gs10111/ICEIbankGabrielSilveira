package br.pucminas.iceibank.transacao;

import br.pucminas.iceibank.config.AgenciaProperties;
import br.pucminas.iceibank.config.DpcProperties;
import br.pucminas.iceibank.config.NuvemProperties;
import br.pucminas.iceibank.nuvem.EventosNuvem;
import br.pucminas.iceibank.modelo.conta.Conta;
import br.pucminas.iceibank.modelo.evento.Evento;
import br.pucminas.iceibank.modelo.particao.Particionador;
import br.pucminas.iceibank.modelo.relogio.RelogioVetorial;
import br.pucminas.iceibank.repositorio.EstadoDuravel;
import br.pucminas.iceibank.repositorio.RegistroDeEventos;
import br.pucminas.iceibank.seguranca.SegurancaProperties;
import br.pucminas.iceibank.servico.ChaveIdempotenciaConflitanteException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.ResourceAccessException;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CoordenadorTest {
    private static final int LIDER = 2;
    private static final List<String> URLS =
            List.of("http://localhost:4016", "http://localhost:4017", "http://localhost:4018");
    private static final DpcProperties DPC = new DpcProperties(200, 3000, 1000, "", false);

    @TempDir
    Path pasta;

    private final Map<Integer, AgenciaProperties> agencias = new HashMap<>();
    private final Map<Integer, EstadoDuravel> estados = new HashMap<>();
    private final Map<Integer, RegistroDeEventos> registros = new HashMap<>();
    private final Map<Integer, Participante> participantes = new HashMap<>();
    private final Set<Integer> foraDoAr = new HashSet<>();
    private final Set<Integer> recusaDecisao = new HashSet<>();
    private RedeFalsa rede;
    private NuvemFalsa nuvem;
    private Coordenador coordenador;

    @BeforeEach
    void montarTresAgencias() {
        rede = new RedeFalsa();
        nuvem = new NuvemFalsa();
        for (int id = 0; id < 3; id++) {
            AgenciaProperties agencia = new AgenciaProperties(id, 3, URLS, pasta.resolve("agencia-" + id).toString());
            agencias.put(id, agencia);
            estados.put(id, new EstadoDuravel(agencia));
            registros.put(id, new RegistroDeEventos(agencia));
            participantes.put(id, new Participante(agencia, new Particionador(3), estados.get(id),
                    new RelogioVetorial(id, 3), registros.get(id), rede, new InjetorDeFalhas(agencia, DPC)));
        }
        coordenador = novoCoordenador();
        estados.get(0).inserir(new Conta(0, "Ana", new BigDecimal("1000.00")));
        estados.get(0).inserir(new Conta(3, "Diego", new BigDecimal("300.00")));
        estados.get(1).inserir(new Conta(1, "Bruno", new BigDecimal("800.00")));
        estados.get(2).inserir(new Conta(2, "Carla", new BigDecimal("500.00")));
    }

    private Coordenador novoCoordenador() {
        return novoCoordenador(LIDER);
    }

    private Coordenador novoCoordenador(int id) {
        return new Coordenador(agencias.get(id), new Particionador(3), estados.get(id),
                new RelogioVetorial(id, 3), registros.get(id), rede, new InjetorDeFalhas(agencias.get(id), DPC),
                nuvem);
    }

    private Conta conta(int id) {
        return estados.get(id % 3).buscar(id).orElseThrow();
    }

    private BigDecimal somaDosSaldos() {
        return estados.values().stream().flatMap(e -> e.todas().stream())
                .map(Conta::saldo).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal somaDasReservas() {
        return estados.values().stream().flatMap(e -> e.todas().stream())
                .map(Conta::reservado).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private List<String> eventosDa(int agencia) {
        return registros.get(agencia).ultimos(200).stream().map(Evento::tipo).toList();
    }

    @Nested
    @DisplayName("caminho feliz e abortos")
    class Basico {
        @Test
        @DisplayName("todos votam SIM: COMMIT, debito e credito aplicados, nada reservado, soma preservada")
        void commit() {
            BigDecimal antes = somaDosSaldos();

            ResultadoTransferencia r = coordenador.coordenar(0, 1, new BigDecimal("100.00"), null);

            assertThat(r.resultado()).isEqualTo(Decisao.COMMIT);
            assertThat(r.pendentesDeConfirmacao()).isEmpty();
            assertThat(r.saldoOrigem()).isEqualByComparingTo("900.00");
            assertThat(conta(0).saldo()).isEqualByComparingTo("900.00");
            assertThat(conta(1).saldo()).isEqualByComparingTo("900.00");
            assertThat(somaDosSaldos()).isEqualByComparingTo(antes);
            assertThat(somaDasReservas()).isEqualByComparingTo("0");
            assertThat(estados.get(LIDER).coordenacoes().get(r.txId()).estado())
                    .isEqualTo(Coordenacao.Estado.CONCLUIDA);
            assertThat(eventosDa(LIDER)).contains("2PC_INICIO", "2PC_DECISAO_COMMIT", "2PC_CONCLUIDA");
        }

        @Test
        @DisplayName("saldo insuficiente: ABORT com o motivo, sem nenhum efeito residual")
        void abortPorSaldo() {
            ResultadoTransferencia r = coordenador.coordenar(3, 1, new BigDecimal("5000.00"), null);

            assertThat(r.resultado()).isEqualTo(Decisao.ABORT);
            assertThat(r.motivos()).anySatisfy(m -> assertThat(m).contains("saldo insuficiente"));
            assertThat(r.erro()).contains("saldo insuficiente");
            assertThat(conta(3).saldo()).isEqualByComparingTo("300.00");
            assertThat(conta(1).saldo()).isEqualByComparingTo("800.00");
            assertThat(somaDasReservas()).isEqualByComparingTo("0");
        }

        @Test
        @DisplayName("destino inexistente: o debito NAO fica aplicado (o caso em que o Sprint 2 perdia dinheiro)")
        void destinoInexistenteNaoPerdeDinheiro() {
            BigDecimal antes = somaDosSaldos();

            ResultadoTransferencia r = coordenador.coordenar(0, 99, new BigDecimal("100.00"), null);

            assertThat(r.resultado()).isEqualTo(Decisao.ABORT);
            assertThat(conta(0).saldo()).isEqualByComparingTo("1000.00");
            assertThat(conta(0).reservado()).isEqualByComparingTo("0");
            assertThat(somaDosSaldos()).isEqualByComparingTo(antes);
        }

        @Test
        @DisplayName("origem e destino na mesma agencia: ela participa duas vezes e o COMMIT aplica as duas")
        void mesmaAgencia() {
            ResultadoTransferencia r = coordenador.coordenar(0, 3, new BigDecimal("50.00"), null);

            assertThat(r.resultado()).isEqualTo(Decisao.COMMIT);
            assertThat(conta(0).saldo()).isEqualByComparingTo("950.00");
            assertThat(conta(3).saldo()).isEqualByComparingTo("350.00");
        }

        @Test
        @DisplayName("a coordenadora tambem e participante: credito na conta da propria lider")
        void coordenadoraTambemParticipa() {
            ResultadoTransferencia r = coordenador.coordenar(1, 2, new BigDecimal("10.00"), null);

            assertThat(r.resultado()).isEqualTo(Decisao.COMMIT);
            assertThat(conta(2).saldo()).isEqualByComparingTo("510.00");
        }
    }

    @Nested
    @DisplayName("falhas")
    class Falhas {
        @Test
        @DisplayName("participante fora do ar na fase 1: timeout conta como NAO, ABORT, reserva da origem liberada")
        void participanteForaNaVotacao() {
            foraDoAr.add(1);

            ResultadoTransferencia r = coordenador.coordenar(0, 1, new BigDecimal("100.00"), null);

            assertThat(r.resultado()).isEqualTo(Decisao.ABORT);
            assertThat(r.motivos()).anySatisfy(m -> assertThat(m).contains("nao respondeu"));
            assertThat(conta(0).reservado()).isEqualByComparingTo("0");
            assertThat(eventosDa(LIDER)).contains("2PC_VOTO_TIMEOUT");
        }

        @Test
        @DisplayName("decisao COMMIT nao chega ao credito: fica pendente e a reentrega completa depois")
        void reentregaCompletaOCommit() {
            BigDecimal antes = somaDosSaldos();
            recusaDecisao.add(1);

            ResultadoTransferencia r = coordenador.coordenar(0, 1, new BigDecimal("100.00"), null);

            assertThat(r.resultado()).isEqualTo(Decisao.COMMIT);
            assertThat(r.pendentesDeConfirmacao()).containsExactly(1);
            assertThat(conta(1).saldo()).isEqualByComparingTo("800.00");
            assertThat(estados.get(LIDER).coordenacoes().get(r.txId()).estado())
                    .isEqualTo(Coordenacao.Estado.DECIDIDA);

            recusaDecisao.clear();
            coordenador.reentregarPendentes();

            assertThat(conta(1).saldo()).isEqualByComparingTo("900.00");
            assertThat(somaDosSaldos()).isEqualByComparingTo(antes);
            assertThat(estados.get(LIDER).coordenacoes().get(r.txId()).estado())
                    .isEqualTo(Coordenacao.Estado.CONCLUIDA);
        }

        @Test
        @DisplayName("coordenadora cai antes de decidir: ao voltar presume ABORT e os participantes liberam a reserva")
        void abortoPresumido() {
            String txId = "tx-orfa";
            Coordenacao.Membro debito = new Coordenacao.Membro(0,
                    new Operacao(Operacao.Tipo.DEBITO, 0, new BigDecimal("100.00")), null, null, false, null);
            Coordenacao.Membro credito = new Coordenacao.Membro(1,
                    new Operacao(Operacao.Tipo.CREDITO, 1, new BigDecimal("100.00")), null, null, false, null);
            estados.get(LIDER).alterar(() -> estados.get(LIDER).coordenacoes().put(txId,
                    new Coordenacao(txId, Coordenacao.Estado.PREPARANDO, null, List.of(debito, credito))));
            participantes.get(0).preparar(new MensagemDpc.Preparar(txId, debito.operacao(), LIDER, null));
            participantes.get(1).preparar(new MensagemDpc.Preparar(txId, credito.operacao(), LIDER, null));
            assertThat(conta(0).reservado()).isEqualByComparingTo("100.00");

            Coordenador reiniciado = novoCoordenador();
            reiniciado.recuperar();
            coordenador = reiniciado;
            participantes.get(0).resolverEmDuvida();
            participantes.get(1).resolverEmDuvida();

            assertThat(reiniciado.statusDe(txId).decisao()).isEqualTo("ABORT");
            assertThat(eventosDa(LIDER)).contains("2PC_ABORTO_PRESUMIDO");
            assertThat(estados.get(LIDER).coordenacoes().get(txId).participantes())
                    .allSatisfy(m -> assertThat(m.motivo()).contains("aborto presumido"));
            assertThat(conta(0).saldo()).isEqualByComparingTo("1000.00");
            assertThat(conta(1).saldo()).isEqualByComparingTo("800.00");
            assertThat(somaDasReservas()).isEqualByComparingTo("0");
        }

        @Test
        @DisplayName("a decisao ja gravada sobrevive a queda da coordenadora e e entregue depois")
        void decisaoGravadaSobreviveAQueda() {
            foraDoAr.add(0);
            foraDoAr.add(1);
            String txId = "tx-decidida";
            Coordenacao.Membro debito = new Coordenacao.Membro(0,
                    new Operacao(Operacao.Tipo.DEBITO, 0, new BigDecimal("100.00")), Voto.SIM, null, false, null);
            Coordenacao.Membro credito = new Coordenacao.Membro(1,
                    new Operacao(Operacao.Tipo.CREDITO, 1, new BigDecimal("100.00")), Voto.SIM, null, false, null);
            participantes.get(0).preparar(new MensagemDpc.Preparar(txId, debito.operacao(), LIDER, null));
            participantes.get(1).preparar(new MensagemDpc.Preparar(txId, credito.operacao(), LIDER, null));
            estados.get(LIDER).alterar(() -> estados.get(LIDER).coordenacoes().put(txId,
                    new Coordenacao(txId, Coordenacao.Estado.DECIDIDA, Decisao.COMMIT, List.of(debito, credito))));

            Coordenador reiniciado = novoCoordenador();
            reiniciado.recuperar();
            foraDoAr.clear();
            reiniciado.reentregarPendentes();

            assertThat(conta(0).saldo()).isEqualByComparingTo("900.00");
            assertThat(conta(1).saldo()).isEqualByComparingTo("900.00");
        }

        @Test
        @DisplayName("participante pergunta por transacao que a coordenadora nao conhece: ABORT")
        void desconhecidaEhAbort() {
            assertThat(coordenador.statusDe("nunca-existiu").decisao()).isEqualTo("ABORT");
        }
    }

    @Nested
    @DisplayName("caixa de saida (outbox) do comprovante")
    class CaixaDeSaida {
        private boolean publicado(String txId) {
            return estados.get(LIDER).coordenacoes().get(txId).comprovantePublicado();
        }

        @Test
        @DisplayName("a decisao sai do 2PC ja na caixa de saida, gravada junto com ela, e a publicacao a marca como enviada")
        void decisaoEntraNaCaixaEPublica() {
            ResultadoTransferencia commit = coordenador.coordenar(0, 1, new BigDecimal("100.00"), null);
            ResultadoTransferencia abort = coordenador.coordenar(3, 1, new BigDecimal("5000.00"), null);
            assertThat(nuvem.publicadas).isEmpty();
            assertThat(publicado(commit.txId())).isFalse();

            coordenador.publicarComprovantesPendentes();

            assertThat(nuvem.publicadas).containsExactlyInAnyOrder(commit.txId() + ":COMMIT", abort.txId() + ":ABORT");
            assertThat(publicado(commit.txId())).isTrue();
            assertThat(publicado(abort.txId())).isTrue();
        }

        @Test
        @DisplayName("topico ainda sem inscricao (nuvem recem-criada): nada sai, tudo fica na caixa")
        void topicoSemInscricaoSegura() {
            ResultadoTransferencia r = coordenador.coordenar(0, 1, new BigDecimal("100.00"), null);
            nuvem.pronta = false;

            coordenador.publicarComprovantesPendentes();

            assertThat(nuvem.tentativas).isZero();
            assertThat(publicado(r.txId())).isFalse();
        }

        @Test
        @DisplayName("ja publicado nao sai de novo")
        void naoRepublica() {
            coordenador.coordenar(0, 1, new BigDecimal("100.00"), null);
            coordenador.publicarComprovantesPendentes();

            coordenador.publicarComprovantesPendentes();

            assertThat(nuvem.publicadas).hasSize(1);
        }

        @Test
        @DisplayName("nuvem fora do ar: o evento fica na caixa e sai quando ela volta")
        void nuvemForaFicaPendente() {
            ResultadoTransferencia r = coordenador.coordenar(0, 1, new BigDecimal("100.00"), null);
            nuvem.foraDoAr = true;
            coordenador.publicarComprovantesPendentes();
            assertThat(publicado(r.txId())).isFalse();

            nuvem.foraDoAr = false;
            coordenador.publicarComprovantesPendentes();

            assertThat(publicado(r.txId())).isTrue();
            assertThat(nuvem.publicadas).containsExactly(r.txId() + ":COMMIT");
        }

        @Test
        @DisplayName("queda entre gravar a decisao e publicar: a coordenadora que volta publica o que ficou na caixa")
        void quedaEntreDecidirEPublicar() {
            Coordenacao.Membro debito = new Coordenacao.Membro(0,
                    new Operacao(Operacao.Tipo.DEBITO, 0, new BigDecimal("100.00")), Voto.SIM, null, true, null);
            Coordenacao.Membro credito = new Coordenacao.Membro(1,
                    new Operacao(Operacao.Tipo.CREDITO, 1, new BigDecimal("100.00")), Voto.SIM, null, true, null);
            estados.get(LIDER).alterar(() -> estados.get(LIDER).coordenacoes().put("tx-caiu",
                    new Coordenacao("tx-caiu", Coordenacao.Estado.CONCLUIDA, Decisao.COMMIT, List.of(debito, credito))));

            Coordenador reiniciado = novoCoordenador();
            reiniciado.recuperar();
            reiniciado.publicarComprovantesPendentes();

            assertThat(nuvem.publicadas).containsExactly("tx-caiu:COMMIT");
        }

        @Test
        @DisplayName("aborto presumido tambem gera comprovante: a transacao que ficou na fase 1 vira ABORT publicado")
        void abortoPresumidoPublica() {
            Coordenacao.Membro debito = new Coordenacao.Membro(0,
                    new Operacao(Operacao.Tipo.DEBITO, 0, new BigDecimal("100.00")), null, null, false, null);
            Coordenacao.Membro credito = new Coordenacao.Membro(1,
                    new Operacao(Operacao.Tipo.CREDITO, 1, new BigDecimal("100.00")), null, null, false, null);
            estados.get(LIDER).alterar(() -> estados.get(LIDER).coordenacoes().put("tx-orfa",
                    new Coordenacao("tx-orfa", Coordenacao.Estado.PREPARANDO, null, List.of(debito, credito))));

            Coordenador reiniciado = novoCoordenador();
            reiniciado.recuperar();
            reiniciado.publicarComprovantesPendentes();

            assertThat(nuvem.publicadas).containsExactly("tx-orfa:ABORT");
        }

        @Test
        @DisplayName("transacao ainda na fase 1 nao tem o que publicar")
        void semDecisaoNaoPublica() {
            Coordenacao.Membro debito = new Coordenacao.Membro(0,
                    new Operacao(Operacao.Tipo.DEBITO, 0, new BigDecimal("100.00")), null, null, false, null);
            estados.get(LIDER).alterar(() -> estados.get(LIDER).coordenacoes().put("tx-votando",
                    new Coordenacao("tx-votando", Coordenacao.Estado.PREPARANDO, null, List.of(debito))));

            coordenador.publicarComprovantesPendentes();

            assertThat(nuvem.publicadas).isEmpty();
        }

        @Test
        @DisplayName("nuvem desligada (sem SNS_TOPIC_ARN): nada sai e nada e marcado, para publicar quando ligarem")
        void nuvemDesligada() {
            ResultadoTransferencia r = coordenador.coordenar(0, 1, new BigDecimal("100.00"), null);
            nuvem.ligada = false;

            coordenador.publicarComprovantesPendentes();

            assertThat(nuvem.tentativas).isZero();
            assertThat(publicado(r.txId())).isFalse();
        }
    }

    @Nested
    @DisplayName("troca de lider com transacao em duvida")
    class TrocaDeLider {
        @Test
        @DisplayName("a nova lider repete a transferencia que a antiga deixou em duvida: ABORT dela, promessa da antiga intacta, e a decisao da antiga vale")
        void novaLiderNaoSequestraATransacao() {
            BigDecimal antes = somaDosSaldos();
            String txId = Coordenador.txIdPara(0, "chave-k");
            Operacao debito = new Operacao(Operacao.Tipo.DEBITO, 0, new BigDecimal("100.00"));
            Operacao credito = new Operacao(Operacao.Tipo.CREDITO, 1, new BigDecimal("100.00"));
            participantes.get(0).preparar(new MensagemDpc.Preparar(txId, debito, LIDER, null));
            participantes.get(1).preparar(new MensagemDpc.Preparar(txId, credito, LIDER, null));

            ResultadoTransferencia daNova = novoCoordenador(1).coordenar(0, 1, new BigDecimal("100.00"), "chave-k");

            assertThat(daNova.txId()).isEqualTo(txId);
            assertThat(daNova.resultado()).isEqualTo(Decisao.ABORT);
            assertThat(daNova.motivos()).singleElement().satisfies(m -> assertThat(m).contains("coordenadora " + LIDER));
            assertThat(conta(0).reservado()).isEqualByComparingTo("100.00");
            assertThat(estados.get(0).participacoes().get(txId + ":DEBITO").estado())
                    .isEqualTo(Participacao.Estado.PREPARADO);

            Coordenacao.Membro md = new Coordenacao.Membro(0, debito, Voto.SIM, null, false, null);
            Coordenacao.Membro mc = new Coordenacao.Membro(1, credito, Voto.SIM, null, false, null);
            estados.get(LIDER).alterar(() -> estados.get(LIDER).coordenacoes().put(txId,
                    new Coordenacao(txId, Coordenacao.Estado.DECIDIDA, Decisao.COMMIT, List.of(md, mc))));
            novoCoordenador().reentregarPendentes();

            assertThat(conta(0).saldo()).isEqualByComparingTo("900.00");
            assertThat(conta(1).saldo()).isEqualByComparingTo("900.00");
            assertThat(somaDosSaldos()).isEqualByComparingTo(antes);
            assertThat(somaDasReservas()).isEqualByComparingTo("0");
        }
    }

    @Nested
    @DisplayName("idempotencia de ponta a ponta")
    class Idempotencia {
        @Test
        @DisplayName("mesma Idempotency-Key duas vezes: um so debito, o segundo pedido recebe o mesmo resultado")
        void mesmaChaveNaoTransfereDuasVezes() {
            ResultadoTransferencia primeiro = coordenador.coordenar(0, 1, new BigDecimal("100.00"), "chave-1");
            ResultadoTransferencia segundo = coordenador.coordenar(0, 1, new BigDecimal("100.00"), "chave-1");

            assertThat(segundo.txId()).isEqualTo(primeiro.txId());
            assertThat(segundo.reenvio()).isTrue();
            assertThat(segundo.resultado()).isEqualTo(Decisao.COMMIT);
            assertThat(conta(0).saldo()).isEqualByComparingTo("900.00");
        }

        @Test
        @DisplayName("mesma chave com outra transferencia: conflito, nada aplicado")
        void mesmaChaveOutraOperacao() {
            coordenador.coordenar(0, 1, new BigDecimal("100.00"), "chave-2");

            assertThrows(ChaveIdempotenciaConflitanteException.class,
                    () -> coordenador.coordenar(0, 1, new BigDecimal("999.00"), "chave-2"));
            assertThat(conta(0).saldo()).isEqualByComparingTo("900.00");
        }
    }

    class NuvemFalsa extends EventosNuvem {
        final List<String> publicadas = new java.util.ArrayList<>();
        boolean ligada = true;
        boolean pronta = true;
        boolean foraDoAr = false;
        int tentativas = 0;

        NuvemFalsa() {
            super(new AgenciaProperties(LIDER, 3, URLS, "target"),
                    new NuvemProperties("", "", "us-east-1", 500), new RelogioVetorial(LIDER, 3), null);
        }

        @Override
        public boolean ativo() {
            return ligada;
        }

        @Override
        public boolean prontaParaReceber() {
            return pronta;
        }

        @Override
        public boolean publicar(Coordenacao c) {
            tentativas++;
            if (foraDoAr) {
                return false;
            }
            publicadas.add(c.txId() + ":" + c.decisao());
            return true;
        }
    }

    class RedeFalsa extends MensageiroDpc {
        RedeFalsa() {
            super(new AgenciaProperties(0, 3, URLS, "target"), new SegurancaProperties("x".repeat(32), 900, "t"), DPC);
        }

        private void exigirNoAr(int agencia) {
            if (foraDoAr.contains(agencia)) {
                throw new ResourceAccessException("agencia " + agencia + " fora do ar");
            }
        }

        @Override
        public MensagemDpc.RespostaVoto pedirVoto(int agencia, MensagemDpc.Preparar pedido) {
            exigirNoAr(agencia);
            return participantes.get(agencia).preparar(pedido);
        }

        @Override
        public MensagemDpc.Confirmacao entregarDecisao(int agencia, MensagemDpc.Decidir decisao) {
            exigirNoAr(agencia);
            if (recusaDecisao.contains(agencia)) {
                throw new ResourceAccessException("agencia " + agencia + " caiu antes de confirmar");
            }
            return participantes.get(agencia).decidir(decisao);
        }

        @Override
        public MensagemDpc.Status consultarStatus(int agencia, String txId) {
            exigirNoAr(agencia);
            return coordenador.statusDe(txId);
        }
    }
}
