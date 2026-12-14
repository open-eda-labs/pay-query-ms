package labs.demo;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import org.springframework.test.context.DynamicPropertyRegistry;

/** O que todo teste que sobe o app precisa. Segredos sorteados a cada execução, nunca em arquivo. */
final class Infra {

    static final String JWT_SECRET = secret();

    static String secret() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    /** Para o app que o próprio teste sobe com SpringApplicationBuilder. */
    static Map<String, Object> properties() {
        return Map.of("demo.jwt.secret", JWT_SECRET);
    }

    static void register(DynamicPropertyRegistry registry) {
        properties().forEach((name, value) -> registry.add(name, () -> value));
    }
}
