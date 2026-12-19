package labs.demo;

import com.google.common.base.Ticker;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import labs.demo.lib.Config;
import labs.demo.lib.Downstream;
import labs.demo.lib.Jwt;
import labs.demo.lib.Metrics;
import labs.demo.lib.chaos.Chaos;
import labs.demo.lib.chaos.History;
import labs.demo.lib.chaos.Scenario;
import labs.demo.lib.chaos.Scenarios;
import org.apache.commons.configuration2.PropertiesConfiguration;
import org.json.JSONException;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Rotas do antigo demo-service: saúde, downstream simulado, métricas e chaos. */
@RestController
class Routes {

    private static final int MAX_BODY = 4096;
    private static final MediaType PROTOBUF = MediaType.parseMediaType("application/x-protobuf");

    record Health(String status, String service, String banner, String downstream) {}

    private final String bind;
    private final String jwtSecret;
    private final PropertiesConfiguration config = Config.load();
    private final Scenarios scenarios = new Scenarios(Ticker.systemTicker());
    private final Downstream downstream = new Downstream();
    private final Chaos chaos;
    private final Metrics metrics;

    Routes(Metrics metrics, @Value("${server.address}") String bind, @Value("${chaos.jwt.secret:#{null}}") String jwtSecret,
            @Value("${chaos.seed:42}") long seed) {
        this.metrics = metrics;
        this.bind = bind;
        this.jwtSecret = jwtSecret;
        this.chaos = new Chaos(scenarios, new History(), seed);
    }

    @GetMapping("/health")
    Health health(HttpServletRequest req) {
        return new Health("ok", config.getString("service.name"), config.getString("banner").strip(),
                downstream.healthy(self(req)) ? "up" : "down");
    }

    @GetMapping("/work")
    Map<String, String> work(HttpServletRequest req) {
        return Map.of("trabalho", "feito", "downstream", downstream.call(self(req)));
    }

    @GetMapping(value = "/downstream", produces = "text/plain;charset=utf-8")
    String downstream() {
        return "pronto";
    }

    @GetMapping("/metrics")
    ResponseEntity<byte[]> metrics() {
        return ResponseEntity.ok().contentType(PROTOBUF).body(metrics.snapshot().toByteArray());
    }

    @GetMapping("/debug/scenario")
    ResponseEntity<Object> debugScenario(@RequestParam(required = false) String name) throws IOException {
        Scenario s = scenarios.get(Chaos.checkName(name));
        return s == null ? error(404, "cenário desconhecido") : ResponseEntity.ok(s.describe());
    }

    @GetMapping("/chaos/scenarios")
    ResponseEntity<Object> chaosScenarios(@RequestHeader(value = "Authorization", required = false) String auth)
            throws IOException {
        ResponseEntity<Object> denied = denied(auth);
        return denied != null ? denied : ResponseEntity.ok(scenarios.names());
    }

    @PostMapping("/chaos/scenario")
    ResponseEntity<Object> chaosScenario(@RequestHeader(value = "Authorization", required = false) String auth,
            InputStream in) throws IOException {
        ResponseEntity<Object> denied = denied(auth);
        if (denied != null) {
            return denied;
        }
        byte[] body = in.readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY) {
            return error(413, "corpo maior que " + MAX_BODY + " bytes");
        }
        Chaos.Outcome out = chaos.run(scenarioName(body));
        return out == null ? error(404, "cenário desconhecido") : ResponseEntity.status(out.status()).body(out);
    }

    @ExceptionHandler({IllegalArgumentException.class, JSONException.class})
    ResponseEntity<Object> invalid() {
        return error(400, "requisição inválida");
    }

    private String self(HttpServletRequest req) {
        return "http://" + bind + ":" + req.getLocalPort();
    }

    /** Corpo de POST /chaos/scenario: {"name": "..."}; o nome é validado antes de qualquer uso. */
    static String scenarioName(byte[] body) {
        return Chaos.checkName(new JSONObject(new String(body, StandardCharsets.UTF_8)).getString("name"));
    }

    /** /chaos/* exige JWT HS256 próprio; sem segredo configurado, o chaos fica desligado (503). null: liberado. */
    private ResponseEntity<Object> denied(String auth) {
        if (jwtSecret == null || jwtSecret.length() < 32) {
            return error(503, "chaos desligado: defina CHAOS_JWT_SECRET (32+ caracteres)");
        }
        if (auth == null || !auth.startsWith("Bearer ") || !Jwt.verify(jwtSecret, auth.substring(7))) {
            return error(401, "JWT ausente ou inválido");
        }
        return null;
    }

    private static ResponseEntity<Object> error(int status, String message) {
        return ResponseEntity.status(status).body(Map.of("erro", message));
    }
}
