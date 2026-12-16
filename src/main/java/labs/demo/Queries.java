package labs.demo;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import labs.demo.lib.event.LedgerChanged;
import labs.demo.lib.event.PaymentUpdated;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * As duas consultas (pagamentos.md). Dono do dado: o sub do JWT é a conta de quem pede; conta de outro responde
 * 404. Isso ainda deixa saber se um id de pagamento existe (404 contra o 202 do não projetado): pergunta aberta
 * ao Rafa. A leitura nunca decide dinheiro.
 */
@RestController
@RequestMapping("/v1")
class Queries {

    record Balance(@JsonProperty("account_id") String accountId, long version,
            @JsonProperty("posted_cents") long postedCents, @JsonProperty("available_cents") long availableCents) {}

    record Statement(Balance balance, List<LedgerChanged.Entry> entries) {}

    private final JdbcTemplate jdbc;

    Queries(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/payments/{id}")
    ResponseEntity<PaymentUpdated> payment(@PathVariable String id, @AuthenticationPrincipal Jwt caller) {
        List<PaymentUpdated> found = jdbc.query("SELECT * FROM payment WHERE payment_id = ?",
                new DataClassRowMapper<>(PaymentUpdated.class), id);
        if (found.isEmpty()) {
            // Leitura atrasada não é erro: 202 com Retry-After, nunca 503, que sujaria a taxa de erro.
            return ResponseEntity.accepted().header(HttpHeaders.RETRY_AFTER, "1").build();
        }
        PaymentUpdated payment = found.get(0);
        return payment.accountId().equals(caller.getSubject()) ? ResponseEntity.ok(payment) : ResponseEntity.notFound().build();
    }

    @GetMapping("/accounts/{id}/statement")
    ResponseEntity<Statement> statement(@PathVariable String id, @AuthenticationPrincipal Jwt caller) {
        if (!id.equals(caller.getSubject())) {
            return ResponseEntity.notFound().build();
        }
        List<Balance> balance = jdbc.query("SELECT * FROM account WHERE account_id = ?", new DataClassRowMapper<>(Balance.class), id);
        if (balance.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        // shortcut: extrato inteiro, sem paginação nem filtro; paginar quando uma conta passar de centenas de lançamentos.
        List<LedgerChanged.Entry> entries = jdbc.query("SELECT * FROM entry WHERE account_id = ? ORDER BY booked_at, entry_id",
                new DataClassRowMapper<>(LedgerChanged.Entry.class), id);
        return ResponseEntity.ok(new Statement(balance.get(0), entries));
    }
}
