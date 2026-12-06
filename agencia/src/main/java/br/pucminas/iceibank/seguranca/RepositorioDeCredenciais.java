package br.pucminas.iceibank.seguranca;

import br.pucminas.iceibank.repositorio.EstadoDuravel;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class RepositorioDeCredenciais {
    private final EstadoDuravel estado;
    private final BCryptPasswordEncoder cifrador = new BCryptPasswordEncoder();

    public RepositorioDeCredenciais(EstadoDuravel estado) {
        this.estado = estado;
    }

    public void cadastrar(int idConta, String senhaEmTextoPuro) {
        estado.gravarCredencial(idConta, cifrador.encode(senhaEmTextoPuro));
    }

    public boolean senhaConfere(int idConta, String senhaEmTextoPuro) {
        return estado.credencialDe(idConta).filter(cifrada -> cifrador.matches(senhaEmTextoPuro, cifrada)).isPresent();
    }

    public boolean temCredencial(int idConta) {
        return estado.credencialDe(idConta).isPresent();
    }
}
