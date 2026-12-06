package br.pucminas.iceibank.transacao;

import br.pucminas.iceibank.config.AgenciaProperties;
import br.pucminas.iceibank.config.DpcProperties;
import br.pucminas.iceibank.seguranca.FiltroJwt;
import br.pucminas.iceibank.seguranca.SegurancaProperties;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Map;

@Component
public class MensageiroDpc {
    private final AgenciaProperties agencias;
    private final String tokenInterno;
    private final RestClient protocolo;
    private final RestClient encaminhamento;

    public MensageiroDpc(AgenciaProperties agencias, SegurancaProperties seguranca, DpcProperties dpc) {
        this.agencias = agencias;
        this.tokenInterno = seguranca.tokenEntreAgencias();
        this.protocolo = cliente(dpc.timeoutMs());
        this.encaminhamento = cliente(dpc.timeoutEncaminhamentoMs());
    }

    public MensagemDpc.RespostaVoto pedirVoto(int agencia, MensagemDpc.Preparar pedido) {
        return postar(protocolo, agencia, "/2pc/preparar", pedido).body(MensagemDpc.RespostaVoto.class);
    }

    public MensagemDpc.Confirmacao entregarDecisao(int agencia, MensagemDpc.Decidir decisao) {
        return postar(protocolo, agencia, "/2pc/decidir", decisao).body(MensagemDpc.Confirmacao.class);
    }

    public MensagemDpc.Status consultarStatus(int agencia, String txId) {
        return protocolo.get().uri(agencias.urlDa(agencia) + "/2pc/status/{txId}", txId)
                .header(FiltroJwt.CABECALHO_TOKEN_INTERNO, tokenInterno)
                .retrieve().body(MensagemDpc.Status.class);
    }

    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> encaminharCoordenacao(int lider, Map<String, Object> pedido) {
        return encaminhamento.post().uri(agencias.urlDa(lider) + "/2pc/coordenar")
                .header(FiltroJwt.CABECALHO_TOKEN_INTERNO, tokenInterno)
                .contentType(MediaType.APPLICATION_JSON)
                .body(pedido)
                .exchange((requisicao, resposta) -> ResponseEntity.status(resposta.getStatusCode())
                        .body((Map<String, Object>) resposta.bodyTo(Map.class)));
    }

    private RestClient.ResponseSpec postar(RestClient cliente, int agencia, String caminho, Object corpo) {
        return cliente.post().uri(agencias.urlDa(agencia) + caminho)
                .header(FiltroJwt.CABECALHO_TOKEN_INTERNO, tokenInterno)
                .contentType(MediaType.APPLICATION_JSON)
                .body(corpo)
                .retrieve();
    }

    private static RestClient cliente(long timeoutMs) {
        SimpleClientHttpRequestFactory fabrica = new SimpleClientHttpRequestFactory();
        fabrica.setConnectTimeout(Duration.ofMillis(timeoutMs));
        fabrica.setReadTimeout(Duration.ofMillis(timeoutMs));
        return RestClient.builder().requestFactory(fabrica).build();
    }
}
