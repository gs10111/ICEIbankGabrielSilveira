package br.pucminas.iceibank.transacao;

import br.pucminas.iceibank.config.AgenciaProperties;
import br.pucminas.iceibank.nuvem.EventosNuvem;
import br.pucminas.iceibank.modelo.conta.ValorInvalidoException;
import br.pucminas.iceibank.modelo.particao.Particionador;
import br.pucminas.iceibank.modelo.relogio.CarimboVetorial;
import br.pucminas.iceibank.modelo.relogio.RelogioVetorial;
import br.pucminas.iceibank.repositorio.EstadoDuravel;
import br.pucminas.iceibank.repositorio.RegistroDeEventos;
import br.pucminas.iceibank.servico.ChaveIdempotenciaConflitanteException;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class Coordenador {
    private final int idAgencia;
    private final Particionador particionador;
    private final EstadoDuravel estado;
    private final RelogioVetorial relogio;
    private final RegistroDeEventos registro;
    private final MensageiroDpc mensageiro;
    private final InjetorDeFalhas falhas;
    private final EventosNuvem nuvem;
    private final ExecutorService paralelo = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicBoolean reentregando = new AtomicBoolean(false);
    private final AtomicBoolean publicando = new AtomicBoolean(false);

    public Coordenador(AgenciaProperties agencia, Particionador particionador, EstadoDuravel estado,
                       RelogioVetorial relogio, RegistroDeEventos registro, MensageiroDpc mensageiro,
                       InjetorDeFalhas falhas, EventosNuvem nuvem) {
        this.idAgencia = agencia.id();
        this.particionador = particionador;
        this.estado = estado;
        this.relogio = relogio;
        this.registro = registro;
        this.mensageiro = mensageiro;
        this.falhas = falhas;
        this.nuvem = nuvem;
    }

    public ResultadoTransferencia coordenar(int idOrigem, int idDestino, BigDecimal valor, String chaveIdempotencia) {
        validar(idOrigem, idDestino, valor);
        String txId = txIdPara(idOrigem, chaveIdempotencia);
        List<Coordenacao.Membro> membros = List.of(
                membro(new Operacao(Operacao.Tipo.DEBITO, idOrigem, valor)),
                membro(new Operacao(Operacao.Tipo.CREDITO, idDestino, valor)));

        boolean[] iniciouAgora = {false};
        Coordenacao inicial = estado.alterar(() -> {
            Coordenacao existente = estado.coordenacoes().get(txId);
            if (existente != null) {
                return existente;
            }
            iniciouAgora[0] = true;
            Coordenacao nova = new Coordenacao(txId, Coordenacao.Estado.PREPARANDO, null, membros);
            estado.coordenacoes().put(txId, nova);
            return nova;
        });
        if (!iniciouAgora[0]) {
            return repetida(inicial, idOrigem, idDestino, valor, chaveIdempotencia);
        }
        registro.registrar("2PC_INICIO", relogio.eventoLocal(), Map.of("txId", txId, "idOrigem", idOrigem,
                "idDestino", idDestino, "valor", valor, "coordenador", idAgencia));

        List<Coordenacao.Membro> votados = emParalelo(inicial.participantes(), m -> pedirVoto(txId, m));
        falhas.falhar("coordenador-antes-de-decidir");

        Decisao decisao = votados.stream().allMatch(m -> m.voto() == Voto.SIM) ? Decisao.COMMIT : Decisao.ABORT;
        Coordenacao decidida = estado.alterar(() -> {
            Coordenacao c = inicial.decidida(decisao, votados);
            estado.coordenacoes().put(txId, c);
            return c;
        });
        registro.registrar("2PC_DECISAO_" + decisao, relogio.eventoLocal(), Map.of("txId", txId));
        falhas.falhar("coordenador-apos-decidir");

        entregar(decidida);
        return resumo(estado.coordenacoes().get(txId), false);
    }

    public MensagemDpc.Status statusDe(String txId) {
        Coordenacao c = estado.coordenacoes().get(txId);
        if (c == null) {
            return new MensagemDpc.Status(txId, Decisao.ABORT.name(), "transacao desconhecida: aborto presumido");
        }
        if (c.decisao() == null) {
            return new MensagemDpc.Status(txId, "EM_ANDAMENTO", null);
        }
        return new MensagemDpc.Status(txId, c.decisao().name(), null);
    }

    @PostConstruct
    public void recuperar() {
        List<String> abortadas = estado.alterar(() -> estado.coordenacoes().values().stream()
                .filter(c -> c.estado() == Coordenacao.Estado.PREPARANDO)
                .map(c -> {
                    estado.coordenacoes().put(c.txId(), c.decidida(Decisao.ABORT, c.participantes().stream()
                            .map(m -> m.comVoto(Voto.NAO, "a coordenadora caiu antes de decidir: aborto presumido"))
                            .toList()));
                    return c.txId();
                })
                .toList());
        for (String txId : abortadas) {
            registro.registrar("2PC_ABORTO_PRESUMIDO", relogio.eventoLocal(), Map.of("txId", txId));
        }
    }

    public void publicarComprovantesPendentes() {
        if (!nuvem.ativo() || !publicando.compareAndSet(false, true)) {
            return;
        }
        try {
            List<Coordenacao> pendentes = estado.coordenacoes().values().stream()
                    .filter(Coordenacao::comprovantePendente).toList();
            if (pendentes.isEmpty() || !nuvem.prontaParaReceber()) {
                return;
            }
            for (Coordenacao pendente : pendentes) {
                if (nuvem.publicar(pendente)) {
                    estado.alterar(() -> estado.coordenacoes().computeIfPresent(pendente.txId(),
                            (txId, atual) -> atual.comComprovantePublicado()));
                }
            }
        } finally {
            publicando.set(false);
        }
    }

    public void reentregarPendentes() {
        if (!reentregando.compareAndSet(false, true)) {
            return;
        }
        try {
            estado.coordenacoes().values().stream()
                    .filter(c -> c.estado() == Coordenacao.Estado.DECIDIDA)
                    .toList()
                    .forEach(this::entregar);
        } finally {
            reentregando.set(false);
        }
    }

    private Coordenacao.Membro pedirVoto(String txId, Coordenacao.Membro m) {
        CarimboVetorial envio = relogio.aoEnviar();
        registro.registrar("2PC_PREPARAR_ENVIADO", envio, Map.of("txId", txId, "para", m.agencia(),
                "tipo", m.operacao().tipo().name(), "idConta", m.operacao().idConta(), "valor", m.operacao().valor()));
        try {
            MensagemDpc.RespostaVoto resposta = mensageiro.pedirVoto(m.agencia(),
                    new MensagemDpc.Preparar(txId, m.operacao(), idAgencia, envio.valores()));
            receber(resposta.vetorEnvio());
            return m.comVoto(resposta.voto(), resposta.motivo());
        } catch (RuntimeException e) {
            registro.registrar("2PC_VOTO_TIMEOUT", relogio.eventoLocal(),
                    Map.of("txId", txId, "agencia", m.agencia(), "erro", String.valueOf(e.getMessage())));
            return m.comVoto(Voto.NAO, "agencia " + m.agencia() + " nao respondeu a tempo");
        }
    }

    private void entregar(Coordenacao c) {
        emParalelo(c.participantes(), m -> {
            if (!m.confirmou()) {
                entregarA(c, m);
            }
            return m;
        });
    }

    private void entregarA(Coordenacao c, Coordenacao.Membro m) {
        CarimboVetorial envio = relogio.aoEnviar();
        registro.registrar("2PC_DECISAO_ENVIADA", envio,
                Map.of("txId", c.txId(), "para", m.agencia(), "decisao", c.decisao().name()));
        try {
            MensagemDpc.Confirmacao confirmacao = mensageiro.entregarDecisao(m.agencia(),
                    new MensagemDpc.Decidir(c.txId(), c.decisao(), idAgencia, envio.valores()));
            receber(confirmacao.vetorEnvio());
            BigDecimal saldo = confirmacao.saldos() == null ? null : confirmacao.saldos().get(m.operacao().idConta());
            confirmar(c.txId(), m.operacao().tipo(), saldo);
        } catch (RuntimeException e) {
            System.err.println("[2pc] decisao de " + c.txId() + " nao chegou a agencia " + m.agencia()
                    + "; a reentrega tenta de novo: " + e.getMessage());
        }
    }

    private void confirmar(String txId, Operacao.Tipo tipo, BigDecimal saldo) {
        Coordenacao.Estado[] antesDepois = new Coordenacao.Estado[2];
        estado.alterar(() -> estado.coordenacoes().computeIfPresent(txId, (chave, c) -> {
            Coordenacao nova = c.comConfirmacao(tipo, saldo);
            antesDepois[0] = c.estado();
            antesDepois[1] = nova.estado();
            return nova;
        }));
        if (antesDepois[0] == Coordenacao.Estado.DECIDIDA && antesDepois[1] == Coordenacao.Estado.CONCLUIDA) {
            Coordenacao c = estado.coordenacoes().get(txId);
            registro.registrar("2PC_CONCLUIDA", relogio.eventoLocal(),
                    Map.of("txId", txId, "decisao", c.decisao().name()));
        }
    }

    private ResultadoTransferencia repetida(Coordenacao existente, int idOrigem, int idDestino, BigDecimal valor,
                                            String chave) {
        if (!existente.mesmaOperacaoQue(idOrigem, idDestino, valor)) {
            throw new ChaveIdempotenciaConflitanteException("chave de idempotencia '" + chave
                    + "' ja foi usada para outra transferencia desta conta: gere uma chave nova");
        }
        if (existente.decisao() == null) {
            throw new ChaveIdempotenciaConflitanteException("a transferencia com a chave '" + chave
                    + "' ainda esta em andamento (" + existente.txId() + "): consulte de novo em instantes");
        }
        return resumo(existente, true);
    }

    private ResultadoTransferencia resumo(Coordenacao c, boolean reenvio) {
        List<String> motivos = c.participantes().stream()
                .filter(m -> m.voto() != Voto.SIM).map(Coordenacao.Membro::motivo).distinct()
                .filter(Objects::nonNull).toList();
        List<Integer> pendentes = c.participantes().stream()
                .filter(m -> !m.confirmou()).map(Coordenacao.Membro::agencia).distinct().toList();
        Coordenacao.Membro debito = c.membro(Operacao.Tipo.DEBITO);
        Coordenacao.Membro credito = c.membro(Operacao.Tipo.CREDITO);

        String mensagem;
        String erro = null;
        if (c.decisao() == Decisao.COMMIT && pendentes.isEmpty()) {
            mensagem = "Transferencia concluida pelo 2PC (coordenadora: agencia " + idAgencia + ").";
        } else if (c.decisao() == Decisao.COMMIT) {
            mensagem = "Transferencia confirmada (COMMIT gravado pela agencia " + idAgencia + "); a decisao ainda"
                    + " sera entregue a agencia " + pendentes.stream().map(String::valueOf)
                    .collect(Collectors.joining(", ")) + ".";
        } else {
            mensagem = "Transferencia abortada pelo 2PC: " + String.join("; ", motivos) + ". Nenhum valor foi movido.";
            erro = mensagem;
        }
        return new ResultadoTransferencia(c.txId(), c.decisao(), idAgencia, mensagem, erro, motivos, pendentes,
                debito.operacao().idConta(), credito.operacao().idConta(), debito.operacao().valor(),
                debito.saldoAposDecisao(), reenvio);
    }

    private void validar(int idOrigem, int idDestino, BigDecimal valor) {
        if (valor == null || valor.signum() <= 0) {
            throw new ValorInvalidoException("valor deve ser positivo: " + valor);
        }
        if (idOrigem == idDestino) {
            throw new ValorInvalidoException("origem e destino nao podem ser a mesma conta: " + idOrigem);
        }
        particionador.agenciaResponsavel(idOrigem);
        particionador.agenciaResponsavel(idDestino);
    }

    private Coordenacao.Membro membro(Operacao operacao) {
        return new Coordenacao.Membro(particionador.agenciaResponsavel(operacao.idConta()), operacao,
                null, null, false, null);
    }

    static String txIdPara(int idOrigem, String chaveIdempotencia) {
        if (chaveIdempotencia == null || chaveIdempotencia.isBlank()) {
            return UUID.randomUUID().toString();
        }
        String semente = "transferencia:" + idOrigem + ":" + chaveIdempotencia;
        return UUID.nameUUIDFromBytes(semente.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private List<Coordenacao.Membro> emParalelo(List<Coordenacao.Membro> membros,
                                                Function<Coordenacao.Membro, Coordenacao.Membro> acao) {
        List<CompletableFuture<Coordenacao.Membro>> futuros = membros.stream()
                .map(m -> CompletableFuture.supplyAsync(() -> acao.apply(m), paralelo))
                .toList();
        return futuros.stream().map(CompletableFuture::join).toList();
    }

    private void receber(List<Integer> vetorEnvio) {
        if (vetorEnvio != null && !vetorEnvio.isEmpty()) {
            relogio.aoReceber(new CarimboVetorial(vetorEnvio));
        }
    }
}
