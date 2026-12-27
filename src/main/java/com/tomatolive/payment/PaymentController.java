package com.tomatolive.payment;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.error.ApiException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
public class PaymentController {
    private final String secret;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    public PaymentController(@Value("${app.webhook-secret}") String secret, JdbcTemplate jdbc,
            TransactionTemplate tx, ObjectMapper json) {
        this.secret = secret;
        this.jdbc = jdbc;
        this.tx = tx;
        this.json = json;
    }

    @PostMapping("/api/payments/webhook")
    public Map<String, Boolean> webhook(@RequestBody byte[] raw, // raw bytes: the signature covers them exactly
            @RequestHeader(value = "X-Signature", required = false) String signature) {
        verify(raw, signature);
        JsonNode event;
        try {
            event = json.readTree(new String(raw, StandardCharsets.UTF_8));
        } catch (JsonProcessingException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_JSON", "Body is not JSON");
        }
        String eventId = event.path("id").asText("");
        if (eventId.isEmpty() || eventId.length() > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_EVENT", "Missing event id");
        }
        if (!"payment.succeeded".equals(event.path("type").asText())) {
            return Map.of("ignored", true);
        }
        long orderId = event.path("data").path("order_id").asLong(0);
        BigDecimal amount = event.path("data").path("amount").decimalValue();
        tx.executeWithoutResult(status -> {
            var rows = jdbc.queryForList("SELECT total FROM orders WHERE id = ? FOR UPDATE", orderId);
            if (rows.isEmpty()) {
                throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "No such order");
            }
            if (amount.compareTo((BigDecimal) rows.get(0).get("total")) != 0) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "AMOUNT_MISMATCH", "Amount differs from total");
            }
            try {
                jdbc.update("INSERT INTO payment_events (id, order_id) VALUES (?, ?)", eventId, orderId);
            } catch (DuplicateKeyException e) {
                throw new ApiException(HttpStatus.CONFLICT, "DUPLICATE_EVENT", "Event already processed");
            }
            jdbc.update("UPDATE orders SET paid = TRUE WHERE id = ?", orderId);
        });
        return Map.of("received", true);
    }

    // Header format: t=<unix seconds>,v1=<hex HMAC-SHA256 of "t.body">
    private void verify(byte[] raw, String header) {
        String t = null;
        String v1 = null;
        for (String part : header == null ? new String[0] : header.split(",")) {
            if (part.startsWith("t=")) t = part.substring(2);
            if (part.startsWith("v1=")) v1 = part.substring(3);
        }
        try {
            if (t == null || v1 == null || Math.abs(System.currentTimeMillis() / 1000 - Long.parseLong(t)) > 300) {
                throw forged(); // missing, or older than 5 minutes (stops replays of captured requests)
            }
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((t + ".").getBytes(StandardCharsets.UTF_8));
            byte[] expected = mac.doFinal(raw);
            if (!MessageDigest.isEqual(expected, HexFormat.of().parseHex(v1))) { // constant-time comparison
                throw forged();
            }
        } catch (IllegalArgumentException e) { // bad number or bad hex
            throw forged();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ApiException forged() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "BAD_SIGNATURE", "Signature check failed");
    }
}
