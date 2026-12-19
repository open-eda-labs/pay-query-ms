package labs.demo;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.nats.client.Connection;
import io.nats.client.JetStreamApiException;
import io.nats.client.Nats;
import io.nats.client.api.ConsumerInfo;
import io.nats.client.api.StreamConfiguration;
import io.nats.client.impl.Headers;
import io.nats.client.impl.NatsMessage;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * O que todo teste que sobe o app precisa: PostgreSQL e NATS reais (DATABASE_URL e NATS_URL, ou Testcontainers
 * quando faltam, nas imagens do compose do pay-platform), segredo do JWT sorteado e o stream do contrato.
 */
final class Infra {

    static final String JWT_SECRET = secret();
    static final String JDBC_URL;
    static final String DB_USER;
    static final Connection NATS;
    static final HttpClient HTTP = HttpClient.newHttpClient();

    static {
        try {
            String db = System.getenv("DATABASE_URL");
            if (db == null) {
                db = startPostgres();
            }
            // servico.md: no Java, o teste converte DATABASE_URL para jdbc:postgresql:// e passa o usuário à parte.
            URI uri = URI.create(db);
            JDBC_URL = "jdbc:postgresql://" + uri.getHost() + ":" + uri.getPort() + uri.getPath();
            DB_USER = uri.getUserInfo();
            String nats = System.getenv("NATS_URL");
            if (nats == null) {
                GenericContainer<?> container = new GenericContainer<>("nats:2.11.17-alpine").withCommand("-js")
                        .withExposedPorts(4222).waitingFor(Wait.forLogMessage(".*Server is ready.*", 1));
                container.start();
                nats = "nats://" + container.getHost() + ":" + container.getMappedPort(4222);
            }
            NATS = Nats.connect(nats);
            String stream = Files.readString(Path.of("contract/events/stream.json"));
            NATS.jetStreamManagement().addStream(StreamConfiguration.instance(stream));
        } catch (IOException | InterruptedException | JetStreamApiException | SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Papel e esquema do serviço como no db/roles.sql do pay-platform; a migração roda como pay_query. */
    @SuppressWarnings("resource") // vive até o fim da JVM; o Ryuk do Testcontainers remove
    private static String startPostgres() throws SQLException {
        PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:18.7").withEnv("POSTGRES_HOST_AUTH_METHOD", "trust");
        pg.start();
        try (java.sql.Connection c = DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
                Statement st = c.createStatement()) {
            st.execute("CREATE ROLE pay_query LOGIN");
            st.execute("CREATE SCHEMA query AUTHORIZATION pay_query");
            st.execute("ALTER ROLE pay_query SET search_path = query");
        }
        return "postgres://pay_query@" + pg.getHost() + ":" + pg.getMappedPort(5432) + "/" + pg.getDatabaseName();
    }

    /** 64 bytes: dá para assinar também em HS512 com o mesmo segredo (teste de algoritmo errado). */
    static String secret() {
        byte[] bytes = new byte[64];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    /** Para o app que o próprio teste sobe com SpringApplicationBuilder. */
    static Map<String, Object> properties() {
        return Map.of("demo.jwt.secret", JWT_SECRET, "spring.datasource.url", JDBC_URL,
                "spring.datasource.username", DB_USER, "nats.url", NATS.getConnectedUrl());
    }

    static void register(DynamicPropertyRegistry registry) {
        properties().forEach((name, value) -> registry.add(name, () -> value));
    }

    static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    /** Evento como os outboxes publicam: cabeçalhos do headers/schema.yaml e o mesmo ce-id em todo reenvio. */
    record Event(String subject, String ceId, String body) {}

    static Event payment(String payment, String account, long version, String status) {
        return new Event("payment.updated", id("evt"), """
                {"payment_id":"%s","account_id":"%s","version":%d,"status":"%s","amount_cents":1050,\
                "end_to_end_id":"E1234ABCD202612141530abcDEF12345"}""".formatted(payment, account, version, status));
    }

    static Event ledger(String account, long version, long posted, long available, String entry) {
        return new Event("ledger.changed", id("evt"), """
                {"account_id":"%s","version":%d,"posted_cents":%d,"available_cents":%d%s}"""
                .formatted(account, version, posted, available, entry == null ? "" : ",\"entry\":" + entry));
    }

    static String entry(String entry, String payment, long cents, String kind) {
        return """
                {"entry_id":"%s","payment_id":"%s","amount_cents":%d,"kind":"%s","booked_at":"2026-12-14T15:30:02Z"}"""
                .formatted(entry, payment, cents, kind);
    }

    static void publish(Event e) {
        publish(e, "pay-test");
    }

    static void publish(Event e, String source) {
        Map<String, String> h = new HashMap<>(Map.of("ce-id", e.ceId(), "ce-source", source, "ce-type", e.subject(),
                "ce-time", "2026-12-14T15:30:01.123Z", "traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"));
        publish(e.subject(), h, e.body());
    }

    static void publish(String subject, Map<String, String> headers, String body) {
        Headers h = new Headers();
        headers.forEach(h::put);
        try {
            NATS.jetStream().publish(NatsMessage.builder().subject(subject).headers(h)
                    .data(body.getBytes(StandardCharsets.UTF_8)).build());
        } catch (IOException | JetStreamApiException e) {
            throw new IllegalStateException(e);
        }
    }

    static ConsumerInfo consumer() throws IOException, JetStreamApiException {
        return NATS.jetStreamManagement().getConsumerInfo("PAY", "pay-query");
    }

    /** A leitura alcançou o stream: nada por entregar e nada à espera de confirmação. */
    static boolean caughtUp() {
        try {
            ConsumerInfo c = consumer();
            return c.getNumPending() == 0 && c.getNumAckPending() == 0;
        } catch (IOException | JetStreamApiException e) {
            return false;
        }
    }

    static String token(String account) throws JOSEException {
        return token(JWSAlgorithm.HS256, JWT_SECRET, new JWTClaimsSet.Builder().subject(account)
                .expirationTime(Date.from(Instant.now().plus(Duration.ofMinutes(5)))).build());
    }

    static String token(JWSAlgorithm alg, String secret, JWTClaimsSet claims) throws JOSEException {
        SignedJWT jwt = new SignedJWT(new JWSHeader(alg), claims);
        jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }

    static HttpResponse<String> get(int port, String path, String token) throws IOException, InterruptedException {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (token != null) {
            req.header("Authorization", "Bearer " + token);
        }
        return HTTP.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }
}
