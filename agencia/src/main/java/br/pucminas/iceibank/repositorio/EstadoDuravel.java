package br.pucminas.iceibank.repositorio;

import br.pucminas.iceibank.config.AgenciaProperties;
import br.pucminas.iceibank.modelo.conta.Conta;
import br.pucminas.iceibank.transacao.Coordenacao;
import br.pucminas.iceibank.transacao.Participacao;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

@Repository
public class EstadoDuravel {
    record ContaGravada(int id, String nome, BigDecimal saldo, BigDecimal reservado) { }

    record Gravacao(List<ContaGravada> contas, Map<Integer, String> credenciais,
                    List<Coordenacao> coordenacoes, List<Participacao> participacoes) { }

    private final Path arquivo;
    private final Path temporario;
    private final ObjectMapper json = new ObjectMapper();
    private final Map<Integer, Conta> contas = new ConcurrentHashMap<>();
    private final Map<Integer, String> credenciais = new ConcurrentHashMap<>();
    private final Map<String, Coordenacao> coordenacoes = new ConcurrentHashMap<>();
    private final Map<String, Participacao> participacoes = new ConcurrentHashMap<>();

    @Autowired
    public EstadoDuravel(AgenciaProperties propriedades) {
        this(Path.of(propriedades.pastaDados()).resolve("estado-" + propriedades.nome() + ".json"));
    }

    public EstadoDuravel(Path arquivo) {
        this.arquivo = arquivo;
        this.temporario = Path.of(arquivo + ".tmp");
        try {
            Files.createDirectories(arquivo.toAbsolutePath().getParent());
        } catch (IOException e) {
            throw new UncheckedIOException("nao foi possivel criar a pasta do estado: " + arquivo, e);
        }
        carregar();
    }

    public Optional<Conta> buscar(int id) {
        return Optional.ofNullable(contas.get(id));
    }

    public boolean existe(int id) {
        return contas.containsKey(id);
    }

    public Collection<Conta> todas() {
        return Collections.unmodifiableCollection(contas.values());
    }

    public synchronized void inserir(Conta conta) {
        contas.put(conta.id(), conta);
        salvar();
    }

    public Optional<String> credencialDe(int idConta) {
        return Optional.ofNullable(credenciais.get(idConta));
    }

    public synchronized void gravarCredencial(int idConta, String senhaCifrada) {
        credenciais.put(idConta, senhaCifrada);
        salvar();
    }

    public Map<String, Coordenacao> coordenacoes() {
        return coordenacoes;
    }

    public Map<String, Participacao> participacoes() {
        return participacoes;
    }

    public synchronized <T> T alterar(Supplier<T> mudanca) {
        T resultado = mudanca.get();
        salvar();
        return resultado;
    }

    public synchronized void alterar(Runnable mudanca) {
        mudanca.run();
        salvar();
    }

    public Path arquivo() {
        return arquivo;
    }

    private void carregar() {
        if (!Files.exists(arquivo)) {
            return;
        }
        try {
            Gravacao gravacao = json.readValue(arquivo.toFile(), Gravacao.class);
            for (ContaGravada c : gravacao.contas()) {
                contas.put(c.id(), new Conta(c.id(), c.nome(), c.saldo(), c.reservado()));
            }
            if (gravacao.credenciais() != null) {
                credenciais.putAll(gravacao.credenciais());
            }
            if (gravacao.coordenacoes() != null) {
                gravacao.coordenacoes().forEach(c -> coordenacoes.put(c.txId(), c));
            }
            if (gravacao.participacoes() != null) {
                gravacao.participacoes().forEach(p -> participacoes.put(p.chave(), p));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("estado ilegivel em " + arquivo, e);
        }
    }

    private void salvar() {
        List<ContaGravada> gravadas = contas.values().stream()
                .map(c -> new ContaGravada(c.id(), c.nome(), c.saldo(), c.reservado()))
                .sorted((a, b) -> Integer.compare(a.id(), b.id()))
                .toList();
        try {
            byte[] bytes = json.writeValueAsBytes(new Gravacao(gravadas, new TreeMap<>(credenciais),
                    List.copyOf(coordenacoes.values()), List.copyOf(participacoes.values())));
            try (FileChannel canal = FileChannel.open(temporario, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                canal.write(ByteBuffer.wrap(bytes));
                canal.force(true);
            }
            Files.move(temporario, arquivo, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException("falha ao gravar o estado em " + arquivo, e);
        }
    }
}
