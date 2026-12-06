package br.pucminas.iceibank.transacao;

import br.pucminas.iceibank.config.AgenciaProperties;
import br.pucminas.iceibank.modelo.conta.Conta;
import br.pucminas.iceibank.modelo.particao.Particionador;
import br.pucminas.iceibank.modelo.relogio.CarimboVetorial;
import br.pucminas.iceibank.modelo.relogio.RelogioVetorial;
import br.pucminas.iceibank.repositorio.EstadoDuravel;
import br.pucminas.iceibank.repositorio.RegistroDeEventos;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class Participante {
    private final int idAgencia;
    private final Particionador particionador;
    private final EstadoDuravel estado;
    private final RelogioVetorial relogio;
    private final RegistroDeEventos registro;
    private final MensageiroDpc mensageiro;
    private final InjetorDeFalhas falhas;
    private final Set<String> avisouBloqueio = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean resolvendo = new AtomicBoolean(false);

    public Participante(AgenciaProperties agencia, Particionador particionador, EstadoDuravel estado,
                        RelogioVetorial relogio, RegistroDeEventos registro, MensageiroDpc mensageiro,
                        InjetorDeFalhas falhas) {
        this.idAgencia = agencia.id();
        this.particionador = particionador;
        this.estado = estado;
        this.relogio = relogio;
        this.registro = registro;
        this.mensageiro = mensageiro;
        this.falhas = falhas;
    }

    public MensagemDpc.RespostaVoto preparar(MensagemDpc.Preparar pedido) {
        receber(pedido.vetorEnvio());
        Operacao operacao = pedido.operacao();
        String chave = Participacao.chave(pedido.txId(), operacao.tipo());

        boolean[] votouAgora = {false};
        Participacao participacao = estado.alterar(() -> {
            Optional<Participacao> deOutra = daTransacao(pedido.txId()).stream()
                    .filter(p -> p.coordenador() != pedido.coordenador()).findFirst();
            if (deOutra.isPresent()) {
                votouAgora[0] = true;
                return new Participacao(pedido.txId(), pedido.coordenador(), operacao, Participacao.Estado.ABORTADO,
                        "transacao " + pedido.txId() + " ja tem voto prometido a coordenadora "
                                + deOutra.get().coordenador() + "; so ela decide");
            }
            Participacao existente = estado.participacoes().get(chave);
            if (existente != null) {
                return existente;
            }
            votouAgora[0] = true;
            Optional<String> motivo = motivoParaRecusar(operacao);
            if (motivo.isEmpty() && operacao.tipo() == Operacao.Tipo.DEBITO) {
                contaDe(operacao).reservar(operacao.valor());
            }
            Participacao nova = new Participacao(pedido.txId(), pedido.coordenador(), operacao,
                    motivo.isEmpty() ? Participacao.Estado.PREPARADO : Participacao.Estado.ABORTADO,
                    motivo.orElse(null));
            estado.participacoes().put(chave, nova);
            return nova;
        });

        Voto voto = participacao.estado() == Participacao.Estado.ABORTADO ? Voto.NAO : Voto.SIM;
        if (votouAgora[0]) {
            registro.registrar(voto == Voto.SIM ? "2PC_VOTO_SIM" : "2PC_VOTO_NAO", relogio.eventoLocal(),
                    detalhes(participacao));
            if (voto == Voto.SIM) {
                falhas.falhar("participante-apos-votar");
            }
        }
        return new MensagemDpc.RespostaVoto(voto, participacao.motivo(), relogio.aoEnviar().valores());
    }

    public MensagemDpc.Confirmacao decidir(MensagemDpc.Decidir pedido) {
        receber(pedido.vetorEnvio());
        List<Participacao> minhas = daTransacao(pedido.txId(), pedido.coordenador());
        if (minhas.isEmpty()) {
            if (pedido.decisao() == Decisao.ABORT) {
                return new MensagemDpc.Confirmacao(true, Map.of(), relogio.aoEnviar().valores());
            }
            throw new TransacaoDesconhecidaException(
                    "transacao " + pedido.txId() + " desconhecida por este participante: COMMIT recusado");
        }
        if (minhas.stream().anyMatch(p -> p.estado() == Participacao.Estado.PREPARADO)) {
            falhas.falhar("participante-antes-de-aplicar");
        }

        List<Participacao> aplicadas = new ArrayList<>();
        Map<Integer, BigDecimal> saldos = estado.alterar(() -> {
            Map<Integer, BigDecimal> depois = new TreeMap<>();
            for (Participacao p : daTransacao(pedido.txId(), pedido.coordenador())) {
                Conta conta = contaDe(p.operacao());
                if (p.estado() == Participacao.Estado.PREPARADO) {
                    aplicar(pedido.decisao(), p.operacao(), conta);
                    estado.participacoes().put(p.chave(), p.com(pedido.decisao() == Decisao.COMMIT
                            ? Participacao.Estado.COMMITADO : Participacao.Estado.ABORTADO));
                    aplicadas.add(p);
                }
                if (conta != null) {
                    depois.put(conta.id(), conta.saldo());
                }
            }
            return depois;
        });

        for (Participacao p : aplicadas) {
            registro.registrar("2PC_" + pedido.decisao() + "_APLICADO", relogio.eventoLocal(), detalhes(p));
        }
        return new MensagemDpc.Confirmacao(true, saldos, relogio.aoEnviar().valores());
    }

    public void resolverEmDuvida() {
        if (!resolvendo.compareAndSet(false, true)) {
            return;
        }
        try {
            Set<Participacao> emDuvida = new LinkedHashSet<>();
            Set<String> jaConsultadas = new LinkedHashSet<>();
            for (Participacao p : estado.participacoes().values()) {
                if (p.estado() == Participacao.Estado.PREPARADO && jaConsultadas.add(p.txId())) {
                    emDuvida.add(p);
                }
            }
            emDuvida.forEach(this::consultarCoordenador);
        } finally {
            resolvendo.set(false);
        }
    }

    private void consultarCoordenador(Participacao p) {
        try {
            MensagemDpc.Status status = mensageiro.consultarStatus(p.coordenador(), p.txId());
            if (status == null || !(Decisao.COMMIT.name().equals(status.decisao())
                    || Decisao.ABORT.name().equals(status.decisao()))) {
                return;
            }
            Decisao decisao = Decisao.valueOf(status.decisao());
            registro.registrar("2PC_RESOLVIDA_POR_CONSULTA", relogio.eventoLocal(),
                    Map.of("txId", p.txId(), "decisao", decisao.name(), "coordenador", p.coordenador(),
                            "idConta", p.operacao().idConta()));
            decidir(new MensagemDpc.Decidir(p.txId(), decisao, p.coordenador(), null));
            avisouBloqueio.remove(p.txId());
        } catch (RestClientException e) {
            if (avisouBloqueio.add(p.txId())) {
                registro.registrar("2PC_BLOQUEADA_AGUARDANDO_COORDENADOR", relogio.eventoLocal(),
                        Map.of("txId", p.txId(), "coordenador", p.coordenador(),
                                "idConta", p.operacao().idConta(), "valor", p.operacao().valor()));
            }
        }
    }

    private Optional<String> motivoParaRecusar(Operacao operacao) {
        if (operacao.valor() == null || operacao.valor().signum() <= 0) {
            return Optional.of("valor invalido: " + operacao.valor());
        }
        if (operacao.idConta() < 0 || !particionador.pertenceA(operacao.idConta(), idAgencia)) {
            return Optional.of("conta " + operacao.idConta() + " nao pertence a agencia " + idAgencia);
        }
        Conta conta = contaDe(operacao);
        if (conta == null) {
            return Optional.of("conta " + operacao.idConta() + " nao encontrada na agencia " + idAgencia);
        }
        if (operacao.tipo() == Operacao.Tipo.DEBITO && conta.disponivel().compareTo(operacao.valor()) < 0) {
            return Optional.of("saldo insuficiente na conta " + conta.id() + ": disponivel=" + conta.disponivel()
                    + ", valor=" + operacao.valor());
        }
        return Optional.empty();
    }

    private static void aplicar(Decisao decisao, Operacao operacao, Conta conta) {
        boolean debito = operacao.tipo() == Operacao.Tipo.DEBITO;
        if (decisao == Decisao.COMMIT && debito) {
            conta.efetivarReserva(operacao.valor());
        } else if (decisao == Decisao.COMMIT) {
            conta.depositar(operacao.valor());
        } else if (debito) {
            conta.liberarReserva(operacao.valor());
        }
    }

    private List<Participacao> daTransacao(String txId) {
        return estado.participacoes().values().stream().filter(p -> p.txId().equals(txId)).toList();
    }

    private List<Participacao> daTransacao(String txId, int coordenador) {
        return daTransacao(txId).stream().filter(p -> p.coordenador() == coordenador).toList();
    }

    private Conta contaDe(Operacao operacao) {
        return estado.buscar(operacao.idConta()).orElse(null);
    }

    private void receber(List<Integer> vetorEnvio) {
        if (vetorEnvio != null && !vetorEnvio.isEmpty()) {
            relogio.aoReceber(new CarimboVetorial(vetorEnvio));
        }
    }

    private static Map<String, Object> detalhes(Participacao p) {
        Map<String, Object> detalhes = new LinkedHashMap<>();
        detalhes.put("txId", p.txId());
        detalhes.put("tipo", p.operacao().tipo().name());
        detalhes.put("idConta", p.operacao().idConta());
        detalhes.put("valor", p.operacao().valor());
        detalhes.put("coordenador", p.coordenador());
        if (p.motivo() != null) {
            detalhes.put("motivo", p.motivo());
        }
        return detalhes;
    }
}
