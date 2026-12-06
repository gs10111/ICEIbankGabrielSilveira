package br.pucminas.iceibank.nuvem;

import br.pucminas.iceibank.config.AgenciaProperties;
import br.pucminas.iceibank.config.NuvemProperties;
import br.pucminas.iceibank.modelo.relogio.RelogioVetorial;
import br.pucminas.iceibank.repositorio.RegistroDeEventos;
import br.pucminas.iceibank.transacao.Coordenacao;
import br.pucminas.iceibank.transacao.Operacao;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.SnsClientBuilder;
import software.amazon.awssdk.services.sns.model.PublishRequest;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class EventosNuvem {
    private final int idAgencia;
    private final NuvemProperties nuvem;
    private final RelogioVetorial relogio;
    private final RegistroDeEventos registro;
    private final ObjectMapper json = new ObjectMapper();
    private SnsClient sns;

    public EventosNuvem(AgenciaProperties agencia, NuvemProperties nuvem, RelogioVetorial relogio,
                        RegistroDeEventos registro) {
        this.idAgencia = agencia.id();
        this.nuvem = nuvem;
        this.relogio = relogio;
        this.registro = registro;
    }

    public boolean ativo() {
        return nuvem.snsTopicArn() != null && !nuvem.snsTopicArn().isBlank();
    }

    public boolean prontaParaReceber() {
        if (!ativo()) {
            return false;
        }
        try {
            if (contarInscricoes() > 0) {
                return true;
            }
            registro.registrar("NUVEM_TOPICO_SEM_INSCRICAO", relogio.eventoLocal(), Map.of("topico", nuvem.snsTopicArn()));
        } catch (RuntimeException e) {
            registro.registrar("NUVEM_INDISPONIVEL", relogio.eventoLocal(), Map.of("erro", e.getClass().getSimpleName()));
        }
        return false;
    }

    public boolean publicar(Coordenacao coordenacao) {
        if (!ativo()) {
            return false;
        }
        try {
            enviar(mensagem(coordenacao));
            registro.registrar("NUVEM_EVENTO_PUBLICADO", relogio.eventoLocal(), Map.of("txId", coordenacao.txId()));
            return true;
        } catch (RuntimeException e) {
            registro.registrar("NUVEM_PUBLICACAO_FALHOU", relogio.eventoLocal(),
                    Map.of("txId", coordenacao.txId(), "erro", e.getClass().getSimpleName()));
            return false;
        }
    }

    protected void enviar(String mensagem) {
        cliente().publish(PublishRequest.builder().topicArn(nuvem.snsTopicArn()).message(mensagem).build());
    }

    protected int contarInscricoes() {
        return cliente().listSubscriptionsByTopic(r -> r.topicArn(nuvem.snsTopicArn())).subscriptions().size();
    }

    private String mensagem(Coordenacao c) {
        Operacao debito = c.membro(Operacao.Tipo.DEBITO).operacao();
        Operacao credito = c.membro(Operacao.Tipo.CREDITO).operacao();
        Map<String, Object> evento = new LinkedHashMap<>();
        evento.put("txId", c.txId());
        evento.put("resultado", c.decisao().name());
        evento.put("idOrigem", debito.idConta());
        evento.put("idDestino", credito.idConta());
        evento.put("valor", debito.valor());
        evento.put("coordenador", idAgencia);
        evento.put("decididaEm", Instant.now().toString());
        try {
            return json.writeValueAsString(evento);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("evento da nuvem nao serializou", e);
        }
    }

    private synchronized SnsClient cliente() {
        if (sns == null) {
            Duration prazo = Duration.ofMillis(nuvem.timeoutMs());
            SnsClientBuilder construtor = SnsClient.builder()
                    .region(Region.of(nuvem.regiao()))
                    .httpClient(UrlConnectionHttpClient.builder().connectionTimeout(prazo).socketTimeout(prazo).build())
                    .overrideConfiguration(c -> c.apiCallTimeout(prazo).retryStrategy(r -> r.maxAttempts(1)));
            if (nuvem.endpoint() != null && !nuvem.endpoint().isBlank()) {
                construtor.endpointOverride(URI.create(nuvem.endpoint()));
            }
            sns = construtor.build();
        }
        return sns;
    }
}
