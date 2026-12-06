package br.pucminas.iceibank.controle;

import br.pucminas.iceibank.modelo.relogio.RelogioVetorial;
import br.pucminas.iceibank.repositorio.EstadoDuravel;
import br.pucminas.iceibank.servico.ServicoBully;
import br.pucminas.iceibank.transacao.Coordenacao;
import br.pucminas.iceibank.transacao.MensagemDpc;
import br.pucminas.iceibank.transacao.Participacao;
import br.pucminas.iceibank.transacao.Participante;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;

@RestController
@RequestMapping("/2pc")
public class ProtocoloController {
    public record ContaVista(int id, BigDecimal saldo, BigDecimal reservado, BigDecimal disponivel) { }

    public record Visao(int agencia, Integer lider, List<Integer> vetor, List<ContaVista> contas,
                        List<Coordenacao> coordenacoes, List<Participacao> participacoes) { }

    private final Participante participante;
    private final EstadoDuravel estado;
    private final RelogioVetorial relogio;
    private final ServicoBully bully;

    public ProtocoloController(Participante participante, EstadoDuravel estado, RelogioVetorial relogio,
                               ServicoBully bully) {
        this.participante = participante;
        this.estado = estado;
        this.relogio = relogio;
        this.bully = bully;
    }

    @PostMapping("/preparar")
    public MensagemDpc.RespostaVoto preparar(@Valid @RequestBody MensagemDpc.Preparar pedido) {
        return participante.preparar(pedido);
    }

    @PostMapping("/decidir")
    public MensagemDpc.Confirmacao decidir(@Valid @RequestBody MensagemDpc.Decidir pedido) {
        return participante.decidir(pedido);
    }

    @GetMapping("/transacoes")
    public Visao transacoes() {
        List<ContaVista> contas = estado.todas().stream()
                .sorted(Comparator.comparingInt(c -> c.id()))
                .map(c -> new ContaVista(c.id(), c.saldo(), c.reservado(), c.disponivel()))
                .toList();
        return new Visao(bully.idAgencia(), bully.liderAtual().orElse(null), relogio.valorAtual().valores(), contas,
                List.copyOf(estado.coordenacoes().values()), List.copyOf(estado.participacoes().values()));
    }
}
