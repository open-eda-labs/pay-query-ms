package labs.demo;

import java.io.IOException;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import labs.demo.lib.Metrics;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.boot.autoconfigure.security.SecurityProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

/** Uma linha de log e uma métrica por requisição, com a rota do código, nunca o texto da requisição. */
// Antes da cadeia do Spring Security: a recusa (401) também vira log e métrica.
@Component
@Order(SecurityProperties.DEFAULT_FILTER_ORDER - 1)
class RequestLog extends OncePerRequestFilter {

    private static final Logger LOG = LogManager.getLogger(RequestLog.class);

    private final Metrics metrics;

    RequestLog(Metrics metrics) {
        this.metrics = metrics;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse resp, FilterChain chain)
            throws ServletException, IOException {
        long start = System.nanoTime();
        try {
            chain.doFilter(req, resp);
        } finally {
            // O padrão só existe quando um controller atendeu: é constante do código, e o método é um dos mapeados.
            Object pattern = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            String route = pattern == null ? "desconhecida" : req.getMethod() + " " + pattern;
            long millis = (System.nanoTime() - start) / 1_000_000;
            LOG.info("requisicao rota={} status={} duracao_ms={}", route, resp.getStatus(), millis);
            metrics.record(route, resp.getStatus(), millis);
        }
    }
}
