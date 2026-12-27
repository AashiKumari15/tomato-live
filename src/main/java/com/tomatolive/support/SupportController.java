package com.tomatolive.support;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomatolive.auth.JwtService;
import com.tomatolive.order.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
public class SupportController {
    public record Ask(@JsonAlias("orderId") @com.fasterxml.jackson.annotation.JsonProperty("order_id") @NotNull Long orderId,
            @NotBlank @Size(max = 500) String question) {}

    private final OrderService orders;
    private final OrderTools tools;
    private final LlmClient llm;
    private final JwtService jwt;
    private final JdbcTemplate jdbc;

    public SupportController(OrderService orders, OrderTools tools, LlmClient llm, JwtService jwt, JdbcTemplate jdbc) {
        this.orders = orders;
        this.tools = tools;
        this.llm = llm;
        this.jwt = jwt;
        this.jdbc = jdbc;
    }

    @PostMapping("/api/support/ask")
    public Map<String, Object> ask(@Valid @RequestBody Ask body,
            @RequestHeader(value = "Authorization", required = false) String auth) {
        var caller = jwt.require(auth);
        orders.findVisible(body.orderId(), caller.id(), caller.role()); // check access BEFORE the AI sees anything
        var facts = tools.getOrder(body.orderId());
        String status = (String) facts.get("status");
        String reason = tools.delayReason(body.orderId());
        String answer = llm.answer(body.orderId(), body.question());
        if (answer == null || inventsStatus(answer, status)) {
            answer = "Your order " + body.orderId() + " is " + status + ". "
                    + (reason.startsWith("NOT_") ? "No delay is detected."
                            : "Likely reason for the delay: " + reason.toLowerCase().replace('_', ' ') + ".");
        }
        return Map.of("answer", answer, "status", status, "delay_reason", reason);
    }

    // Reject a model answer that names a status the order does not have
    private static boolean inventsStatus(String answer, String actual) {
        String text = answer.toUpperCase().replace(' ', '_');
        return Stream.of("PLACED", "ACCEPTED", "READY", "PICKED_UP", "DELIVERED", "CANCELLED")
                .anyMatch(s -> !s.equals(actual) && answer.contains(s))
                || (!actual.equals("DELIVERED") && text.contains("HAS_BEEN_DELIVERED"));
    }

    @GetMapping("/api/ops/delays")
    public List<Map<String, Object>> delays(@RequestHeader(value = "Authorization", required = false) String auth) {
        jwt.requireRole(auth, "admin");
        return jdbc.queryForList("SELECT id FROM orders WHERE status NOT IN ('DELIVERED','CANCELLED') "
                        + "ORDER BY id DESC LIMIT 100", Long.class).stream()
                .map(id -> Map.<String, Object>of("order_id", id, "delay_reason", tools.delayReason(id)))
                .filter(row -> !row.get("delay_reason").equals("NOT_DELAYED"))
                .toList();
    }
}
