package br.pucminas.iceibank.controle;

import br.pucminas.iceibank.seguranca.ConfiguracaoDeSeguranca;
import br.pucminas.iceibank.seguranca.JwtService;
import br.pucminas.iceibank.seguranca.SegurancaProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
class ProtocoloControllerTest {
    private static final String TOKEN = "token-de-teste-entre-agencias";

    @Autowired
    private WebApplicationContext contexto;

    @Autowired
    private JwtService jwtService;

    private MockMvc mvc() {
        return MockMvcBuilders.webAppContextSetup(contexto).addFilters(
                contexto.getBean(ConfiguracaoDeSeguranca.class)
                        .filtroJwt(jwtService, contexto.getBean(SegurancaProperties.class)).getFilter()).build();
    }

    private void postar(String caminho, String corpo, org.springframework.test.web.servlet.ResultMatcher... esperado)
            throws Exception {
        mvc().perform(post(caminho).header("x-token-interno", TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content(corpo))
                .andExpectAll(esperado);
    }

    @Test
    @DisplayName("preparar e decidir pelas rotas: voto SIM, reserva visivel, COMMIT aplicado")
    void preparaEDecide() throws Exception {
        postar("/2pc/preparar", "{\"txId\":\"rota-1\",\"operacao\":{\"tipo\":\"DEBITO\",\"idConta\":3,\"valor\":100},"
                + "\"coordenador\":2,\"vetorEnvio\":[0,0,1]}", status().isOk(), jsonPath("$.voto").value("SIM"));

        mvc().perform(get("/2pc/transacoes").header("x-token-interno", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.participacoes[?(@.txId=='rota-1')].estado").value("PREPARADO"))
                .andExpect(jsonPath("$.contas[?(@.id==3)].reservado").value(100));

        postar("/2pc/decidir", "{\"txId\":\"rota-1\",\"decisao\":\"COMMIT\",\"coordenador\":2}",
                status().isOk(), jsonPath("$.ok").value(true), jsonPath("$.saldos.3").value(200.0));
    }

    @Test
    @DisplayName("COMMIT de transacao que o participante nao conhece: 409")
    void commitDesconhecidoDevolve409() throws Exception {
        postar("/2pc/decidir", "{\"txId\":\"nunca-vista\",\"decisao\":\"COMMIT\",\"coordenador\":2}",
                status().isConflict());
    }

    @Test
    @DisplayName("decisao sem dizer quem e a coordenadora: 400, o participante nao aplica decisao anonima")
    void decisaoSemCoordenadorDevolve400() throws Exception {
        postar("/2pc/decidir", "{\"txId\":\"rota-x\",\"decisao\":\"ABORT\"}", status().isBadRequest());
    }

    @Test
    @DisplayName("pedido de voto sem txId: 400")
    void prepararSemTxId() throws Exception {
        postar("/2pc/preparar", "{\"operacao\":{\"tipo\":\"DEBITO\",\"idConta\":0,\"valor\":1},\"coordenador\":2}",
                status().isBadRequest());
    }
}
