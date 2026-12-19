package com.recon.recon.classify;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(BankFeeSchedule.class)
class ClassifyConfig {

    /**
     * A model on CPU takes ~5-15 s per answer and much longer while it loads, far more than the default HTTP read
     * timeout. Ollama gets its own client with a long one, so the ledger client keeps its short timeout.
     */
    static final Duration MODEL_READ_TIMEOUT = Duration.ofMinutes(2);

    @Bean
    OllamaApi ollamaApi(@Value("${spring.ai.ollama.base-url:http://localhost:11434}") String baseUrl) {
        return ollamaApiAt(baseUrl);
    }

    static OllamaApi ollamaApiAt(String baseUrl) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(MODEL_READ_TIMEOUT);
        return OllamaApi.builder().baseUrl(baseUrl).restClientBuilder(RestClient.builder().requestFactory(factory)).build();
    }
}
