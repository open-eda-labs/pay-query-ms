package labs.demo;

import static labs.demo.Infra.entry;
import static labs.demo.Infra.get;
import static labs.demo.Infra.id;
import static labs.demo.Infra.ledger;
import static labs.demo.Infra.payment;
import static labs.demo.Infra.publish;
import static labs.demo.Infra.token;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** As duas consultas: dono do dado pelo JWT em toda rota e leitura atrasada como 202. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class QueryApiTest {

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Infra.register(registry);
    }

    @Test
    void statementOfAnotherAccountIs404() throws Exception {
        String acc = id("acc");
        String pay = id("pay");
        publish(payment(pay, acc, 1, "SETTLED"));
        publish(ledger(acc, 1, 98_950, 98_950, entry(id("ent"), pay, 1050, "DEBIT")));
        await().atMost(Duration.ofSeconds(30)).until(Infra::caughtUp);

        String owner = token(acc);
        String other = token(id("acc"));
        for (String route : List.of("/v1/payments/" + pay, "/v1/accounts/" + acc + "/statement")) {
            HttpResponse<String> mine = get(port, route, owner);
            assertEquals(200, mine.statusCode(), route);
            assertTrue(mine.body().contains("\"account_id\":\"" + acc + "\""), mine.body());
            assertEquals(404, get(port, route, other).statusCode(), route);
            assertEquals(401, get(port, route, null).statusCode(), route);
            assertEquals(401, get(port, route, "nao-e-um-jwt").statusCode(), route);
        }
        assertTrue(get(port, "/v1/accounts/" + acc + "/statement", owner).body()
                .contains("\"posted_cents\":98950,\"available_cents\":98950"));
    }

    /** Caso 9 da bancada: todo token errado, em toda rota, dá 401. */
    @Test
    void wrongTokenIs401OnEveryRoute() throws Exception {
        String acc = id("acc");
        Date future = Date.from(Instant.now().plus(Duration.ofMinutes(5)));
        JWTClaimsSet valid = new JWTClaimsSet.Builder().subject(acc).expirationTime(future).build();
        Map<String, String> wrong = Map.of(
                "outro segredo", token(JWSAlgorithm.HS256, Infra.secret(), valid),
                "expirado", token(JWSAlgorithm.HS256, Infra.JWT_SECRET, new JWTClaimsSet.Builder().subject(acc)
                        .expirationTime(Date.from(Instant.now().minus(Duration.ofMinutes(5)))).build()),
                "alg none", new PlainJWT(valid).serialize(),
                "HS512", token(JWSAlgorithm.HS512, Infra.JWT_SECRET, valid),
                "sem sub", token(JWSAlgorithm.HS256, Infra.JWT_SECRET, new JWTClaimsSet.Builder().expirationTime(future).build()),
                "sem exp", token(JWSAlgorithm.HS256, Infra.JWT_SECRET, new JWTClaimsSet.Builder().subject(acc).build()));
        for (String route : List.of("/v1/payments/" + id("pay"), "/v1/accounts/" + acc + "/statement")) {
            wrong.forEach((name, jwt) -> {
                try {
                    assertEquals(401, get(port, route, jwt).statusCode(), name + " em " + route);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
        }
    }

    @Test
    void paymentNotProjectedYetIs202WithRetryAfter() throws Exception {
        String acc = id("acc");
        HttpResponse<String> resp = get(port, "/v1/payments/" + id("pay"), token(acc));
        assertEquals(202, resp.statusCode());
        assertEquals(Optional.of("1"), resp.headers().firstValue("Retry-After"));
    }
}
