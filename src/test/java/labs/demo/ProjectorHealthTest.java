package labs.demo;

import static labs.demo.Infra.get;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.nats.client.ConsumerContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.LivenessState;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Leitura parada não fica calada: a vivacidade do Boot cai e a sonda do pod reinicia o serviço. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@DirtiesContext
class ProjectorHealthTest {

    @LocalServerPort
    int port;

    @Autowired
    Projector projector;

    @Autowired
    ApplicationAvailability availability;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Infra.register(registry);
    }

    @Test
    void projectorThatDiesBreaksLiveness() throws Exception {
        assertEquals(200, get(port, "/actuator/health/liveness", null).statusCode());
        ConsumerContext broken = mock(ConsumerContext.class);
        when(broken.fetch(any())).thenThrow(new IllegalStateException("falha sintética"));

        projector.consume(broken);

        assertEquals(LivenessState.BROKEN, availability.getLivenessState());
        assertEquals(503, get(port, "/actuator/health/liveness", null).statusCode());
    }
}
