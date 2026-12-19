package labs.demo;

import io.nats.client.Connection;
import io.nats.client.ConsumerContext;
import io.nats.client.FetchConsumeOptions;
import io.nats.client.FetchConsumer;
import io.nats.client.JetStreamApiException;
import io.nats.client.JetStreamStatusCheckedException;
import io.nats.client.Message;
import io.nats.client.Nats;
import io.nats.client.Options;
import io.nats.client.api.AckPolicy;
import io.nats.client.api.ConsumerConfiguration;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import labs.demo.lib.event.Event;
import labs.demo.lib.event.EventReader;
import labs.demo.lib.event.LedgerChanged;
import labs.demo.lib.event.PaymentUpdated;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.LivenessState;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Monta a leitura com payment.updated e ledger.changed do stream PAY. Consumidor durável; um lote por transação;
 * confirmação manual só depois do commit. Nenhum texto de evento vai para o log (o Log4j é vulnerável de propósito).
 */
@Component
class Projector implements SmartLifecycle {

    private static final Logger LOG = LogManager.getLogger(Projector.class);

    // events/README.md e ADR-0017, item 6: confirmação manual, max_deliver e ack_wait explícitos.
    static final ConsumerConfiguration CONSUMER = ConsumerConfiguration.builder()
            .durable("pay-query")
            .filterSubjects("payment.updated", "ledger.changed")
            .ackPolicy(AckPolicy.Explicit)
            // Maior que o limite da transação do lote (10 s): lote em gravação não é reentregue no meio.
            .ackWait(Duration.ofSeconds(30))
            // Sem limite: a leitura não pode perder evento. Inválido sai pela quarentena, não por max_deliver.
            .maxDeliver(-1)
            .build();
    // Um commit por lote, não por evento; o fetch espera até 1 s por eventos novos.
    static final FetchConsumeOptions BATCH = FetchConsumeOptions.builder().maxMessages(100).expiresIn(1000).build();
    // Lote não gravado volta em 1 s, e não só depois do ack_wait.
    static final Duration RETRY = Duration.ofSeconds(1);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final EventReader reader;
    private final ApplicationEventPublisher events;
    private final String natsUrl;
    private volatile boolean running;
    private Connection nats;
    private Thread thread;

    Projector(JdbcTemplate jdbc, TransactionTemplate tx, EventReader reader, ApplicationEventPublisher events,
            @Value("${nats.url}") String natsUrl) {
        this.jdbc = jdbc;
        this.events = events;
        this.tx = tx;
        this.reader = reader;
        this.natsUrl = natsUrl;
    }

    @Override
    public void start() {
        try {
            // Prazo de conexão explícito; reconexão sem limite, também na partida: a leitura não move dinheiro e
            // precisa alcançar o stream quando o NATS voltar.
            nats = Nats.connectReconnectOnConnect(new Options.Builder().server(natsUrl)
                    .connectionTimeout(Duration.ofSeconds(5)).maxReconnects(-1).build());
        } catch (IOException e) {
            throw new IllegalStateException("opções do NATS inválidas", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        running = true;
        thread = new Thread(() -> consume(consumer()), "projector");
        thread.start();
    }

    /** O consumidor durável, quando o NATS responder. null se a aplicação parou antes. */
    private ConsumerContext consumer() {
        while (running) {
            try {
                return nats.getStreamContext("PAY").createOrUpdateConsumer(CONSUMER);
            } catch (IOException | JetStreamApiException e) {
                LOG.warn("consumidor do NATS indisponível ({}); tenta de novo em {}", e.getClass().getSimpleName(), RETRY);
                sleep();
            }
        }
        return null;
    }

    @Override
    public void stop() {
        running = false;
        try {
            thread.join();
            nats.close();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Laço da thread. Se morrer por erro inesperado, a vivacidade do Boot cai e a sonda do pod reinicia o serviço. */
    void consume(ConsumerContext consumer) {
        try {
            loop(consumer);
        } catch (RuntimeException e) {
            LOG.error("leitura parou ({}); vivacidade BROKEN", e.getClass().getName());
            AvailabilityChangeEvent.publish(events, this, LivenessState.BROKEN);
        }
    }

    private void loop(ConsumerContext consumer) {
        while (running && consumer != null) {
            List<Message> batch = new ArrayList<>();
            try {
                FetchConsumer fetch = consumer.fetch(BATCH);
                for (Message m = fetch.nextMessage(); m != null; m = fetch.nextMessage()) {
                    batch.add(m);
                }
                close(fetch);
            } catch (IOException | JetStreamApiException | JetStreamStatusCheckedException e) {
                LOG.warn("leitura do NATS falhou ({}); tenta de novo em {}", e.getClass().getSimpleName(), RETRY);
                sleep();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            // Erro inesperado do fetch (RuntimeException) sobe até consume(), que derruba a vivacidade.
            if (!batch.isEmpty()) {
                project(batch);
            }
        }
    }

    void project(List<Message> batch) {
        try {
            tx.executeWithoutResult(status -> batch.forEach(this::apply));
        } catch (RuntimeException e) {
            // Só a classe do erro vai para o log; a mensagem pode citar dados.
            LOG.warn("lote de {} eventos não gravado ({}); refaz evento a evento", batch.size(), e.getClass().getSimpleName());
            projectOneByOne(batch);
            return;
        }
        // Depois do commit. Confirmação perdida reentrega o evento, e o par ce-source+ce-id o descarta.
        batch.forEach(Message::ack);
    }

    /**
     * Cada evento num savepoint: o que o banco recusa por causa do próprio evento vai para a quarentena e a fila
     * segue. Falha de infraestrutura (banco fora, esquema quebrado) devolve o lote inteiro, sem confirmar nada.
     */
    private void projectOneByOne(List<Message> batch) {
        try {
            tx.executeWithoutResult(status -> batch.forEach(m -> {
                Object savepoint = status.createSavepoint();
                try {
                    apply(m);
                } catch (DataAccessException e) {
                    if (!causedByEvent(e)) {
                        throw e;
                    }
                    status.rollbackToSavepoint(savepoint);
                    quarantine(m, headers(m), "o banco recusou o evento: SQLSTATE " + sqlState(e));
                }
                status.releaseSavepoint(savepoint);
            }));
        } catch (RuntimeException e) {
            LOG.warn("lote de {} eventos não gravado ({}); volta em {}", batch.size(), e.getClass().getSimpleName(), RETRY);
            batch.forEach(m -> m.nakWithDelay(RETRY));
            return;
        }
        batch.forEach(Message::ack);
    }

    /** Classes do SQLSTATE que vêm do dado: 22 (dado inválido), 23 (restrição), 54 (limite, como linha de índice grande). */
    static boolean causedByEvent(DataAccessException e) {
        String state = sqlState(e);
        return state != null && (state.startsWith("22") || state.startsWith("23") || state.startsWith("54"));
    }

    private static String sqlState(DataAccessException e) {
        return e.getMostSpecificCause() instanceof SQLException sql ? sql.getSQLState() : null;
    }

    private static Map<String, String> headers(Message m) {
        Map<String, String> headers = new HashMap<>();
        if (m.hasHeaders()) {
            m.getHeaders().entrySet().forEach(h -> headers.put(h.getKey(), h.getValue().get(0)));
        }
        return headers;
    }

    /** Idempotente: reentrega do mesmo ce-source e ce-id não duplica a linha (índice único da V2). */
    private void quarantine(Message m, Map<String, String> headers, String reason) {
        jdbc.update("""
                INSERT INTO quarantine (subject, ce_source, ce_id, reason, body) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (subject, md5(ce_source), md5(ce_id)) DO NOTHING""",
                m.getSubject(), headers.get("ce-source"), headers.get("ce-id"), reason, m.getData());
        LOG.warn("evento de {} em quarentena", m.getSubject());
    }

    private void apply(Message m) {
        Map<String, String> headers = headers(m);
        Event event;
        try {
            event = reader.read(m.getSubject(), headers, m.getData());
        } catch (IllegalArgumentException invalid) {
            quarantine(m, headers, invalid.getMessage());
            return;
        }
        if (jdbc.update("INSERT INTO processed_event (source, id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                event.source(), event.id()) == 0) {
            return; // repetição
        }
        // Versão por agregado: o upsert só troca a linha por versão maior; menor ou igual é descartada.
        if (event.body() instanceof PaymentUpdated p) {
            jdbc.update("""
                    INSERT INTO payment (payment_id, account_id, version, status, amount_cents, end_to_end_id)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT (payment_id) DO UPDATE SET account_id = excluded.account_id, version = excluded.version,
                        status = excluded.status, amount_cents = excluded.amount_cents, end_to_end_id = excluded.end_to_end_id
                    WHERE payment.version < excluded.version""",
                    p.paymentId(), p.accountId(), p.version(), p.status(), p.amountCents(), p.endToEndId());
        } else if (event.body() instanceof LedgerChanged l) {
            jdbc.update("""
                    INSERT INTO account (account_id, version, posted_cents, available_cents) VALUES (?, ?, ?, ?)
                    ON CONFLICT (account_id) DO UPDATE SET version = excluded.version,
                        posted_cents = excluded.posted_cents, available_cents = excluded.available_cents
                    WHERE account.version < excluded.version""",
                    l.accountId(), l.version(), l.postedCents(), l.availableCents());
            if (l.entry() != null) {
                LedgerChanged.Entry e = l.entry();
                jdbc.update("""
                        INSERT INTO entry (entry_id, account_id, payment_id, amount_cents, kind, booked_at)
                        VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (entry_id) DO NOTHING""",
                        e.entryId(), l.accountId(), e.paymentId(), e.amountCents(), e.kind(), e.bookedAt());
            }
        }
    }

    /** Só o close() do fetch é protegido: falhar ao fechar um fetch já lido não perde evento. */
    private static void close(FetchConsumer fetch) {
        try {
            fetch.close();
        } catch (Exception e) {
            LOG.warn("fim do fetch falhou ({})", e.getClass().getSimpleName());
        }
    }

    private void sleep() {
        try {
            Thread.sleep(RETRY.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }
}
