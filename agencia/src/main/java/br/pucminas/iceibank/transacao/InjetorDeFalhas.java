package br.pucminas.iceibank.transacao;

import br.pucminas.iceibank.config.AgenciaProperties;
import br.pucminas.iceibank.config.DpcProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

@Component
public class InjetorDeFalhas {
    private final int idAgencia;
    private final Path pastaDados;
    private final String pontoAtivo;

    public InjetorDeFalhas(AgenciaProperties agencia, DpcProperties dpc) {
        this.idAgencia = agencia.id();
        this.pastaDados = Path.of(agencia.pastaDados());
        this.pontoAtivo = dpc.falha() == null ? "" : dpc.falha().trim();
    }

    public void falhar(String ponto) {
        if (!ponto.equals(pontoAtivo)) {
            return;
        }
        Path marcador = pastaDados.resolve("falha-" + idAgencia + "-" + ponto + ".consumida");
        if (Files.exists(marcador)) {
            return;
        }
        try {
            Files.writeString(marcador, Instant.now().toString());
        } catch (IOException e) {
            throw new UncheckedIOException("nao foi possivel gravar o marcador de falha " + marcador, e);
        }
        System.err.println("[FALHA INJETADA] " + ponto + ": derrubando a agencia " + idAgencia + " agora");
        System.err.flush();
        Runtime.getRuntime().halt(1);
    }
}
