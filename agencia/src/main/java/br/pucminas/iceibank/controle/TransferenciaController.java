package br.pucminas.iceibank.controle;

import br.pucminas.iceibank.config.AgenciaProperties;
import br.pucminas.iceibank.controle.dto.ErroResposta;
import br.pucminas.iceibank.controle.dto.TransferenciaRequest;
import br.pucminas.iceibank.servico.OrdemDeTransferencia;
import br.pucminas.iceibank.servico.ServicoBully;
import br.pucminas.iceibank.servico.TransferenciaService;
import br.pucminas.iceibank.transacao.Coordenador;
import br.pucminas.iceibank.transacao.Decisao;
import br.pucminas.iceibank.transacao.MensageiroDpc;
import br.pucminas.iceibank.transacao.ResultadoTransferencia;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientException;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

@RestController
public class TransferenciaController {
    private final TransferenciaService viaMensageria;
    private final Coordenador coordenador;
    private final MensageiroDpc mensageiro;
    private final ServicoBully bully;
    private final int idAgencia;

    public TransferenciaController(TransferenciaService viaMensageria, Coordenador coordenador,
                                   MensageiroDpc mensageiro, ServicoBully bully, AgenciaProperties propriedades) {
        this.viaMensageria = viaMensageria;
        this.coordenador = coordenador;
        this.mensageiro = mensageiro;
        this.bully = bully;
        this.idAgencia = propriedades.id();
    }

    @PostMapping("/transferencias")
    public ResponseEntity<?> transferir(@RequestHeader(value = "Idempotency-Key", required = false) String chaveDoHeader,
                                        @Valid @RequestBody TransferenciaRequest pedido) {
        String chave = chaveDoHeader != null && !chaveDoHeader.isBlank() ? chaveDoHeader : pedido.chaveIdempotencia();

        if ("MENSAGERIA".equalsIgnoreCase(pedido.protocolo())) {
            return ResponseEntity.ok(viaMensageria.executar(
                    new OrdemDeTransferencia(chave, pedido.idOrigem(), pedido.idDestino(), pedido.valor())));
        }

        Optional<Integer> lider = bully.liderAtual();
        if (lider.isEmpty()) {
            return indisponivel("Sem lider eleito no momento: nenhuma transferencia foi iniciada. Tente novamente.");
        }
        if (lider.get() == idAgencia) {
            return comStatus(coordenador.coordenar(pedido.idOrigem(), pedido.idDestino(), pedido.valor(), chave));
        }

        Map<String, Object> encaminhado = new HashMap<>();
        encaminhado.put("idOrigem", pedido.idOrigem());
        encaminhado.put("idDestino", pedido.idDestino());
        encaminhado.put("valor", pedido.valor());
        if (chave != null) {
            encaminhado.put("chaveIdempotencia", chave);
        }
        try {
            return mensageiro.encaminharCoordenacao(lider.get(), encaminhado);
        } catch (RestClientException e) {
            return indisponivel("Coordenadora (agencia " + lider.get() + ") indisponivel. Se ela ja tinha gravado"
                    + " a decisao, a transferencia sera concluida mesmo assim; repita o pedido com a mesma"
                    + " Idempotency-Key para saber o resultado sem transferir duas vezes.");
        }
    }

    @PostMapping("/2pc/coordenar")
    public ResponseEntity<?> coordenarARequisicao(@Valid @RequestBody TransferenciaRequest pedido) {
        if (bully.liderAtual().orElse(-1) != idAgencia) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new ErroResposta("a agencia " + idAgencia + " nao e a lider: nao coordena"));
        }
        return comStatus(coordenador.coordenar(pedido.idOrigem(), pedido.idDestino(), pedido.valor(),
                pedido.chaveIdempotencia()));
    }

    @GetMapping("/2pc/status/{txId}")
    public Object status(@PathVariable String txId) {
        return coordenador.statusDe(txId);
    }

    private static ResponseEntity<ResultadoTransferencia> comStatus(ResultadoTransferencia r) {
        return ResponseEntity.status(r.resultado() == Decisao.COMMIT ? HttpStatus.OK : HttpStatus.UNPROCESSABLE_ENTITY)
                .body(r);
    }

    private static ResponseEntity<ErroResposta> indisponivel(String mensagem) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new ErroResposta(mensagem));
    }
}
