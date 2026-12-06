package br.pucminas.iceibank.transacao;

import br.pucminas.iceibank.config.DpcProperties;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Component
public class AgendaDoProtocolo {
    private final DpcProperties dpc;
    private final Participante participante;
    private final Coordenador coordenador;
    private final ScheduledExecutorService agenda = Executors.newScheduledThreadPool(3, tarefa -> {
        Thread thread = new Thread(tarefa, "2pc-agenda");
        thread.setDaemon(true);
        return thread;
    });

    public AgendaDoProtocolo(DpcProperties dpc, Participante participante, Coordenador coordenador) {
        this.dpc = dpc;
        this.participante = participante;
        this.coordenador = coordenador;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void aoSubir() {
        if (!dpc.ativo()) {
            return;
        }
        agenda.scheduleWithFixedDelay(() -> seguro("resolucao de duvida", participante::resolverEmDuvida),
                0, dpc.intervaloMs(), TimeUnit.MILLISECONDS);
        agenda.scheduleWithFixedDelay(() -> seguro("reentrega de decisoes", coordenador::reentregarPendentes),
                dpc.intervaloMs(), dpc.intervaloMs(), TimeUnit.MILLISECONDS);
        agenda.scheduleWithFixedDelay(() -> seguro("caixa de saida da nuvem", coordenador::publicarComprovantesPendentes),
                dpc.intervaloMs(), dpc.intervaloMs(), TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    public void encerrar() {
        agenda.shutdownNow();
    }

    private static void seguro(String nome, Runnable tarefa) {
        try {
            tarefa.run();
        } catch (RuntimeException e) {
            System.err.println("[2pc] " + nome + " falhou, tenta de novo no proximo ciclo: " + e);
        }
    }
}
