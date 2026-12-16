package labs.demo;

import static labs.demo.Infra.entry;
import static labs.demo.Infra.id;
import static labs.demo.Infra.ledger;
import static labs.demo.Infra.payment;
import static labs.demo.Infra.publish;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import io.nats.client.Message;
import io.nats.client.impl.Headers;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** A leitura montada só por payment.updated e ledger.changed, contra PostgreSQL e NATS reais. */
@SpringBootTest
class ReadModelTest {

    static final Duration WAIT = Duration.ofSeconds(30);

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    Projector projector;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Infra.register(registry);
    }

    /** Tudo o que a leitura sabe de uma conta e de um pagamento, em texto comparável. */
    String snapshot(String account, String payment) {
        return List.of(
                jdbc.queryForList("SELECT * FROM payment WHERE payment_id = ?", payment),
                jdbc.queryForList("SELECT * FROM account WHERE account_id = ?", account),
                jdbc.queryForList("SELECT * FROM entry WHERE account_id = ? ORDER BY entry_id", account)).toString();
    }

    void awaitCaughtUp() {
        await().atMost(WAIT).until(Infra::caughtUp);
    }

    @Test
    void replayFromEmptyGivesSameReadModel() {
        String acc = id("acc");
        String pay = id("pay");
        List<Infra.Event> outboxes = List.of(
                payment(pay, acc, 1, "RECEIVED"), ledger(acc, 1, 100_000, 98_950, null), payment(pay, acc, 2, "RESERVED"),
                payment(pay, acc, 3, "SENT"), payment(pay, acc, 4, "SETTLED"),
                ledger(acc, 2, 98_950, 98_950, entry(id("ent"), pay, 1050, "DEBIT")));
        outboxes.forEach(Infra::publish);
        awaitCaughtUp();
        String before = snapshot(acc, pay);
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM payment WHERE payment_id = ? AND version = 4", Integer.class, pay));

        // Reconstrução (pagamentos.md): esvaziar a leitura e reenviar os dois outboxes, com os mesmos ce-id.
        jdbc.execute("TRUNCATE payment, account, entry, processed_event");
        outboxes.forEach(Infra::publish);

        await().atMost(WAIT).until(() -> snapshot(acc, pay), equalTo(before));
    }

    @Test
    void outOfOrderAndDuplicateEventsConverge() {
        String acc = id("acc");
        String pay = id("pay");
        Infra.Event p1 = payment(pay, acc, 1, "RECEIVED");
        Infra.Event p2 = payment(pay, acc, 2, "RESERVED");
        Infra.Event p3 = payment(pay, acc, 3, "REJECTED");
        String e1 = id("ent");
        String e2 = id("ent");
        Infra.Event l1 = ledger(acc, 1, 2000, 2000, entry(e1, id("pay"), 500, "CREDIT"));
        Infra.Event l2 = ledger(acc, 2, 2500, 2500, entry(e2, id("pay"), 500, "CREDIT"));
        // Mesmo estado com outro ce-id: não é repetição pelo par ce-source+ce-id; a versão igual o descarta.
        Infra.Event l2Again = new Infra.Event(l2.subject(), id("evt"), l2.body());

        List.of(p3, l2, p1, p3, l1, p2, l2Again, l1, l2).forEach(Infra::publish);
        awaitCaughtUp();

        assertEquals(List.of(Map.of("version", 3L, "status", "REJECTED")),
                jdbc.queryForList("SELECT version, status FROM payment WHERE payment_id = ?", pay));
        assertEquals(List.of(Map.of("version", 2L, "posted_cents", 2500L, "available_cents", 2500L)),
                jdbc.queryForList("SELECT version, posted_cents, available_cents FROM account WHERE account_id = ?", acc));
        assertEquals(List.of(e1, e2).stream().sorted().toList(),
                jdbc.queryForList("SELECT entry_id FROM entry WHERE account_id = ? ORDER BY entry_id", String.class, acc));
    }

    /** Mensagem do NATS com os cabeçalhos do contrato, para entregar um lote exato ao Projector. */
    static Message message(Infra.Event e) {
        Headers h = new Headers();
        h.put("ce-id", e.ceId());
        h.put("ce-source", "pay-test");
        h.put("ce-type", e.subject());
        h.put("ce-time", "2026-12-14T15:30:01Z");
        h.put("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
        Message m = mock(Message.class);
        when(m.getSubject()).thenReturn(e.subject());
        when(m.hasHeaders()).thenReturn(true);
        when(m.getHeaders()).thenReturn(h);
        when(m.getData()).thenReturn(e.body().getBytes(StandardCharsets.UTF_8));
        return m;
    }

    @Test
    void ackOnlyAfterCommit() {
        String acc = id("acc");
        String pay = id("pay");
        Message first = message(payment(pay, acc, 1, "RECEIVED"));
        Message second = message(ledger(acc, 1, 1000, 1000, null));
        // Lote de 2; o banco falha no 2º: a tabela account some.
        jdbc.execute("ALTER TABLE account RENAME TO account_fora");
        try {
            projector.project(List.of(first, second));
        } finally {
            jdbc.execute("ALTER TABLE account_fora RENAME TO account");
        }
        // Nada confirmado: os dois voltam, o 1º também. Nada gravado, nada na quarentena.
        verify(first).nakWithDelay(Projector.RETRY);
        verify(second).nakWithDelay(Projector.RETRY);
        verify(first, never()).ack();
        verify(second, never()).ack();
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM payment WHERE payment_id = ?", Integer.class, pay));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM quarantine WHERE convert_from(body, 'UTF8') LIKE ?", Integer.class,
                "%" + acc + "%"));

        // A reentrega, com o banco de volta, grava os dois e confirma depois do commit.
        projector.project(List.of(first, second));
        verify(first).ack();
        verify(second).ack();
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM payment WHERE payment_id = ?", Integer.class, pay));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM account WHERE account_id = ?", Integer.class, acc));
    }

    @Test
    void poisonEventIsQuarantinedAndTheRestIsProjected() {
        String acc = id("acc");
        String before = id("pay");
        String after = id("pay");
        // Válido pelo esquema, mas o banco recusa: ce-source enorme e incompressível estoura o índice de processed_event.
        Infra.Event poison = payment(id("pay"), acc, 1, "SENT");
        StringBuilder source = new StringBuilder();
        while (source.length() < 6000) {
            source.append(UUID.randomUUID());
        }
        publish(payment(before, acc, 1, "SENT"));
        publish(poison, source.toString());
        publish(payment(after, acc, 1, "SENT"));

        awaitCaughtUp();
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM payment WHERE payment_id IN (?, ?)", Integer.class, before, after));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM quarantine WHERE ce_id = ?", Integer.class, poison.ceId()));
    }

    @Test
    void quarantineIsIdempotent() {
        // Reentrega do mesmo evento inválido (mesmo ce-source e ce-id): uma linha só.
        Infra.Event invalid = new Infra.Event("payment.updated", id("evt"), "{nao e json");
        publish(invalid);
        publish(invalid);
        awaitCaughtUp();
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM quarantine WHERE ce_id = ?", Integer.class, invalid.ceId()));
    }

    @Test
    void invalidEventIsQuarantinedAndDoesNotBlock() throws Exception {
        String acc = id("acc");
        List<Infra.Event> invalid = new ArrayList<>();
        // Os casos inválidos do próprio contrato.
        for (String type : List.of("payment.updated", "ledger.changed")) {
            for (JsonNode body : new YAMLMapper().readTree(new File("contract/events/" + type + "/invalid.yaml"))) {
                invalid.add(new Infra.Event(type, id("evt"), body.toString()));
            }
        }
        invalid.add(new Infra.Event("payment.updated", id("evt"), "{nao e json"));
        // O esquema não confere disponível <= lançado; o consumidor confere (events/README.md).
        invalid.add(ledger(acc, 1, 100, 101, null));
        invalid.forEach(Infra::publish);
        String noTrace = id("evt");
        publish("payment.updated", Map.of("ce-id", noTrace, "ce-source", "pay-test", "ce-type", "payment.updated",
                "ce-time", "2026-12-14T15:30:01Z"), payment(id("pay"), acc, 1, "SENT").body());
        String pay = id("pay");
        publish(payment(pay, acc, 1, "SENT"));

        await().atMost(WAIT).until(() -> jdbc.queryForList("SELECT status FROM payment WHERE payment_id = ?", String.class, pay),
                equalTo(List.of("SENT")));
        awaitCaughtUp();
        for (Infra.Event e : invalid) {
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM quarantine WHERE ce_source = 'pay-test' AND ce_id = ?",
                    Integer.class, e.ceId()), e.body());
        }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM quarantine WHERE ce_id = ?", Integer.class, noTrace));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM account WHERE account_id = ?", Integer.class, acc));
    }
}
