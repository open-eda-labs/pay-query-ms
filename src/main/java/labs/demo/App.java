package labs.demo;

import labs.demo.lib.Metrics;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/** Ponto de entrada: Spring Boot com Jetty 9, escutando só em 127.0.0.1 por padrão (application.properties). */
@SpringBootApplication
public class App {

    public static void main(String[] args) {
        SpringApplication.run(App.class, args);
    }

    /** Contadores por rota: o filtro RequestLog grava, GET /metrics lê. INFLUX_URL e INFLUX_TOKEN são opcionais. */
    @Bean
    Metrics metrics(@Value("${influx.url:#{null}}") String influxUrl, @Value("${influx.token:#{null}}") String influxToken) {
        return new Metrics(influxUrl, influxToken);
    }
}
