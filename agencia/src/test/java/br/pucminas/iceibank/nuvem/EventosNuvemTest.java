package br.pucminas.iceibank.nuvem;

import br.pucminas.iceibank.config.AgenciaProperties;
import br.pucminas.iceibank.config.NuvemProperties;
import br.pucminas.iceibank.modelo.evento.Evento;
import br.pucminas.iceibank.modelo.relogio.RelogioVetorial;
import br.pucminas.iceibank.repositorio.RegistroDeEventos;
import br.pucminas.iceibank.transacao.Coordenacao;
import br.pucminas.iceibank.transacao.Decisao;
import br.pucminas.iceibank.transacao.Operacao;
import br.pucminas.iceibank.transacao.Voto;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.core.exception.SdkClientException;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EventosNuvemTest {
    private static final String TOPICO = "arn:aws:sns:us-east-1:000000000000:iceibank-transferencias-concluidas";

    @TempDir
    Path pasta;

    private AgenciaProperties agencia;
    private RegistroDeEventos registro;

    @BeforeEach
    void montar() {
        agencia = new AgenciaProperties(2, 3,
                List.of("http://localhost:4016", "http://localhost:4017", "http://localhost:4018"), pasta.toString());
        registro = new RegistroDeEventos(agencia);
    }

    private EventosFalsos eventos(String topico) {
        return new EventosFalsos(agencia, new NuvemProperties(topico, "http://localhost:4566", "us-east-1", 500),
                new RelogioVetorial(2, 3), registro);
    }

    private static Coordenacao decidida(Decisao decisao) {
        return new Coordenacao("tx-1", Coordenacao.Estado.DECIDIDA, decisao, List.of(
                new Coordenacao.Membro(0, new Operacao(Operacao.Tipo.DEBITO, 0, new BigDecimal("100.00")),
                        Voto.SIM, null, false, null),
                new Coordenacao.Membro(1, new Operacao(Operacao.Tipo.CREDITO, 1, new BigDecimal("100.00")),
                        Voto.SIM, null, false, null)));
    }

    private List<String> tipos() {
        return registro.ultimos(20).stream().map(Evento::tipo).toList();
    }

    @Test
    @DisplayName("sem SNS_TOPIC_ARN a nuvem fica desligada: nada e enviado nem registrado")
    void semTopicoDesligada() {
        EventosFalsos eventos = eventos("");

        assertThat(eventos.ativo()).isFalse();
        assertThat(eventos.publicar(decidida(Decisao.COMMIT))).isFalse();
        assertThat(eventos.enviadas).isEmpty();
        assertThat(tipos()).isEmpty();
    }

    @Test
    @DisplayName("o evento leva txId, resultado, origem, destino, valor, coordenadora e a hora da decisao")
    void conteudoDoEvento() throws Exception {
        EventosFalsos eventos = eventos(TOPICO);

        eventos.publicar(decidida(Decisao.ABORT));

        JsonNode evento = new ObjectMapper().readTree(eventos.enviadas.get(0));
        assertThat(evento.get("txId").asText()).isEqualTo("tx-1");
        assertThat(evento.get("resultado").asText()).isEqualTo("ABORT");
        assertThat(evento.get("idOrigem").asInt()).isEqualTo(0);
        assertThat(evento.get("idDestino").asInt()).isEqualTo(1);
        assertThat(evento.get("valor").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(evento.get("coordenador").asInt()).isEqualTo(2);
        assertThat(evento.get("decididaEm").asText()).isNotBlank();
    }

    @Test
    @DisplayName("publicou: registra NUVEM_EVENTO_PUBLICADO")
    void publicouRegistra() {
        EventosFalsos eventos = eventos(TOPICO);

        assertThat(eventos.publicar(decidida(Decisao.COMMIT))).isTrue();

        assertThat(tipos()).containsExactly("NUVEM_EVENTO_PUBLICADO");
    }

    @Test
    @DisplayName("nuvem fora do ar: registra NUVEM_PUBLICACAO_FALHOU e nao lanca nada para o 2PC")
    void falhaNaoPropaga() {
        EventosFalsos eventos = eventos(TOPICO);
        eventos.foraDoAr = true;

        assertThat(eventos.publicar(decidida(Decisao.COMMIT))).isFalse();

        assertThat(tipos()).containsExactly("NUVEM_PUBLICACAO_FALHOU");
        assertThat(registro.ultimos(1).get(0).detalhes()).containsEntry("erro", "SdkClientException");
    }

    @Test
    @DisplayName("topico sem nenhuma inscricao nao esta pronto: o SNS aceitaria e descartaria o evento")
    void topicoSemInscricaoNaoEstaPronto() {
        EventosFalsos eventos = eventos(TOPICO);
        eventos.inscricoes = 0;

        assertThat(eventos.prontaParaReceber()).isFalse();
        assertThat(tipos()).containsExactly("NUVEM_TOPICO_SEM_INSCRICAO");
    }

    @Test
    @DisplayName("topico com inscricao esta pronto; nuvem fora do ar nao esta")
    void prontidao() {
        EventosFalsos eventos = eventos(TOPICO);
        assertThat(eventos.prontaParaReceber()).isTrue();

        eventos.foraDoAr = true;
        assertThat(eventos.prontaParaReceber()).isFalse();
        assertThat(eventos(TOPICO.replace("iceibank", "x")).prontaParaReceber()).isTrue();
        assertThat(eventos("").prontaParaReceber()).isFalse();
    }

    static class EventosFalsos extends EventosNuvem {
        final List<String> enviadas = new ArrayList<>();
        boolean foraDoAr = false;
        int inscricoes = 1;

        EventosFalsos(AgenciaProperties agencia, NuvemProperties nuvem, RelogioVetorial relogio,
                      RegistroDeEventos registro) {
            super(agencia, nuvem, relogio, registro);
        }

        @Override
        protected void enviar(String mensagem) {
            if (foraDoAr) {
                throw SdkClientException.create("Unable to execute HTTP request: Connection refused");
            }
            enviadas.add(mensagem);
        }

        @Override
        protected int contarInscricoes() {
            if (foraDoAr) {
                throw SdkClientException.create("Unable to execute HTTP request: Connection refused");
            }
            return inscricoes;
        }
    }
}
