package labs.demo;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.WriterAppender;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** #1 log4j-core (e log4j-api): cada requisição gera uma linha de log. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class Log4jCoreTest {

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Infra.register(registry);
    }

    @Test
    void logaCadaRequisicaoNumAppenderEmMemoria() throws Exception {
        logs("/downstream", "INFO requisicao rota=GET /downstream status=200");
    }

    /** O filtro roda antes do Spring Security: a recusa também vira log e métrica. */
    @Test
    void logaARecusaDoSpringSecurity() throws Exception {
        logs("/v1/payments/qualquer", "INFO requisicao rota=desconhecida status=401");
    }

    void logs(String path, String line) throws Exception {
        StringWriter out = new StringWriter();
        LoggerContext ctx = (LoggerContext) LogManager.getContext(false);
        Appender memory = WriterAppender.createAppender(PatternLayout.newBuilder().withPattern("%p %m%n").build(),
                null, out, "memoria", false, true);
        memory.start();
        ctx.getRootLogger().addAppender(memory);
        try {
            HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.discarding());
            // O Jetty pode entregar a resposta antes de o filtro registrar a linha: espera por ela.
            await().until(() -> out.toString().contains(line));
        } finally {
            ctx.getRootLogger().removeAppender(memory);
        }
        assertTrue(out.toString().contains(line), out.toString());
    }
}
