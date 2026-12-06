package br.pucminas.iceibank.controle;

import br.pucminas.iceibank.seguranca.ConfiguracaoDeSeguranca;
import br.pucminas.iceibank.seguranca.JwtService;
import br.pucminas.iceibank.seguranca.SegurancaProperties;
import br.pucminas.iceibank.servico.ServicoBully;
import br.pucminas.iceibank.transacao.Coordenador;
import br.pucminas.iceibank.transacao.Decisao;
import br.pucminas.iceibank.transacao.MensageiroDpc;
import br.pucminas.iceibank.transacao.ResultadoTransferencia;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
class TransferenciaControllerTest {
    private static final String TOKEN_INTERNO = "token-de-teste-entre-agencias";

    @Autowired
    private WebApplicationContext contexto;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private ServicoBully bully;

    @MockitoBean
    private Coordenador coordenador;

    @MockitoBean
    private MensageiroDpc mensageiro;

    private MockMvc mvc() {
        return MockMvcBuilders.webAppContextSetup(contexto).addFilters(
                contexto.getBean(ConfiguracaoDeSeguranca.class)
                        .filtroJwt(jwtService, contexto.getBean(SegurancaProperties.class)).getFilter()).build();
    }

    private ResultActions transferir(String corpo, String... cabecalhoChave) throws Exception {
        var pedido = post("/transferencias").header("Authorization", "Bearer " + jwtService.gerar(0, "Ana", 0))
                .contentType(MediaType.APPLICATION_JSON).content(corpo);
        if (cabecalhoChave.length > 0) {
            pedido = pedido.header("Idempotency-Key", cabecalhoChave[0]);
        }
        return mvc().perform(pedido);
    }

    private static ResultadoTransferencia resultado(Decisao decisao) {
        boolean commit = decisao == Decisao.COMMIT;
        return new ResultadoTransferencia("tx-1", decisao, 0, commit ? "Transferencia concluida" : "abortada",
                commit ? null : "abortada: saldo insuficiente", commit ? List.of() : List.of("saldo insuficiente"),
                List.of(), 0, 1, new BigDecimal("10.00"), commit ? new BigDecimal("990.00") : null, false);
    }

    @Test
    @DisplayName("sem lider eleito: 503 e nada e coordenado")
    void semLider() throws Exception {
        when(bully.liderAtual()).thenReturn(Optional.empty());

        transferir("{\"idOrigem\":0,\"idDestino\":1,\"valor\":10}")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.erro").exists());
        verify(coordenador, never()).coordenar(anyInt(), anyInt(), any(), any());
    }

    @Test
    @DisplayName("esta agencia e a lider: coordena; COMMIT devolve 200 com o recibo que o app e o frontend leem")
    void liderCoordenaCommit() throws Exception {
        when(bully.liderAtual()).thenReturn(Optional.of(0));
        when(coordenador.coordenar(0, 1, new BigDecimal("10"), "k-1")).thenReturn(resultado(Decisao.COMMIT));

        transferir("{\"idOrigem\":0,\"idDestino\":1,\"valor\":10}", "k-1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resultado").value("COMMIT"))
                .andExpect(jsonPath("$.mensagem").exists())
                .andExpect(jsonPath("$.saldoOrigem").value(990.0))
                .andExpect(jsonPath("$.reenvio").value(false));
    }

    @Test
    @DisplayName("ABORT devolve 422 com o campo erro, que o app mostra")
    void abortDevolve422() throws Exception {
        when(bully.liderAtual()).thenReturn(Optional.of(0));
        when(coordenador.coordenar(eq(0), eq(1), any(), any())).thenReturn(resultado(Decisao.ABORT));

        transferir("{\"idOrigem\":0,\"idDestino\":1,\"valor\":10}")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.erro").value("abortada: saldo insuficiente"))
                .andExpect(jsonPath("$.motivos[0]").value("saldo insuficiente"));
    }

    @Test
    @DisplayName("outra agencia e a lider: encaminha com a chave de idempotencia e repassa o status dela")
    void encaminhaParaALider() throws Exception {
        when(bully.liderAtual()).thenReturn(Optional.of(2));
        when(mensageiro.encaminharCoordenacao(eq(2), any()))
                .thenReturn(ResponseEntity.status(422).body(Map.of("resultado", "ABORT", "erro", "sem saldo")));

        transferir("{\"idOrigem\":0,\"idDestino\":1,\"valor\":10}", "k-2")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.erro").value("sem saldo"));
        verify(mensageiro).encaminharCoordenacao(eq(2),
                eq(Map.of("idOrigem", 0, "idDestino", 1, "valor", new BigDecimal("10"), "chaveIdempotencia", "k-2")));
    }

    @Test
    @DisplayName("lider inacessivel: 503 dizendo como descobrir o resultado")
    void liderInacessivel() throws Exception {
        when(bully.liderAtual()).thenReturn(Optional.of(2));
        when(mensageiro.encaminharCoordenacao(eq(2), any())).thenThrow(new ResourceAccessException("timeout"));

        transferir("{\"idOrigem\":0,\"idDestino\":1,\"valor\":10}")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.erro").value(org.hamcrest.Matchers.containsString("Idempotency-Key")));
    }

    @Test
    @DisplayName("POST /2pc/coordenar numa agencia que nao e a lider: 409")
    void coordenarSemSerLider() throws Exception {
        when(bully.liderAtual()).thenReturn(Optional.of(2));

        mvc().perform(post("/2pc/coordenar").header("x-token-interno", TOKEN_INTERNO)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"idOrigem\":0,\"idDestino\":1,\"valor\":10}"))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("protocolo MENSAGERIA mantem o caminho do Sprint 2, sem passar pelo 2PC")
    void modoMensageria() throws Exception {
        transferir("{\"idOrigem\":0,\"idDestino\":3,\"valor\":1,\"protocolo\":\"MENSAGERIA\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.local").value(true));
        verify(coordenador, never()).coordenar(anyInt(), anyInt(), any(), any());
    }
}
