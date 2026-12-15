package labs.demo;

import labs.demo.lib.Metrics;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/** Fora do App para os testes de fatia (JsonTest) não carregarem a web. */
@Configuration(proxyBeanMethods = false)
class Beans {

    /** Contadores por rota: o filtro RequestLog grava, GET /metrics lê. INFLUX_URL e INFLUX_TOKEN são opcionais. */
    @Bean
    Metrics metrics(@Value("${influx.url:#{null}}") String influxUrl, @Value("${influx.token:#{null}}") String influxToken) {
        return new Metrics(influxUrl, influxToken);
    }

    /** Só /v1/** exige JWT (o JwtDecoder vem da demo-lib); as rotas antigas seguem fora do Spring Security, como antes. */
    @Bean
    SecurityFilterChain v1Security(HttpSecurity http) throws Exception {
        return http.antMatcher("/v1/**")
                .authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
                .oauth2ResourceServer(server -> server.jwt())
                .build();
    }
}
