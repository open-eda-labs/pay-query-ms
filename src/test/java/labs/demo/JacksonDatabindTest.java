package labs.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import labs.demo.lib.chaos.Chaos;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;

/** #10 jackson-databind (via jackson-bom): contrato do corpo JSON das respostas, com o ObjectMapper do Boot. */
@JsonTest
class JacksonDatabindTest {

    @Autowired
    ObjectMapper json;

    @Test
    void contratoDoResultadoDoChaos() throws Exception {
        assertEquals("{\"scenario\":\"erro-500\",\"status\":500,\"message\":\"falha\",\"runs\":1}",
                json.writeValueAsString(new Chaos.Outcome("erro-500", 500, "falha", 1)));
    }

    @Test
    void contratoDoHealth() throws Exception {
        assertEquals("{\"status\":\"ok\",\"service\":\"s\",\"banner\":\"b\",\"downstream\":\"up\"}",
                json.writeValueAsString(new Routes.Health("ok", "s", "b", "up")));
    }
}
