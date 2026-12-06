package br.pucminas.iceibank.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "nuvem")
public record NuvemProperties(
        String snsTopicArn,
        String endpoint,
        String regiao,
        @Min(100) long timeoutMs) {
}
