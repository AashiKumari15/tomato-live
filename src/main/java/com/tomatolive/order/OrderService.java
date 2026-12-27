package com.tomatolive.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomatolive.dispatch.DispatchQueue;
import com.tomatolive.error.ApiException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OrderService {
    // The state machine: from each status, the statuses you may move to
    private static final Map<String, Set<String>> NEXT = Map.of(
            "PLACED", Set.of("ACCEPTED", "CANCELLED"),
            "ACCEPTED", Set.of("READY", "CANCELLED"),
            "READY", Set.of("PICKED_UP", "CANCELLED"),
            "PICKED_UP", Set.of("DELIVERED"),
            "DELIVERED", Set.of(),
            "CANCELLED", Set.of());

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final DispatchQueue queue;

    public OrderService(JdbcTemplate jdbc, TransactionTemplate tx, DispatchQueue queue) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.queue = queue;
    }

    public long create(long customerId, String key, JsonNode body) {
        String hash = sha256(body.toString());
        try {
            return tx.execute(status -> {
                // Claim the key first: a second request with the same key waits here, then fails as duplicate
                jdbc.update("INSERT INTO idempotency_keys (customer_id, idem_key, request_hash) VALUES (?, ?, ?)",
                        customerId, key, hash);
                long orderId = insert(customerId, body);
                jdbc.update("UPDATE idempotency_keys SET order_id = ? WHERE customer_id = ? AND idem_key = ?",
                        orderId, customerId, key);
                return orderId;
            });
        } catch (DuplicateKeyException e) {
            var row = jdbc.queryForMap("SELECT request_hash, order_id FROM idempotency_keys "
                    + "WHERE customer_id = ? AND idem_key = ?", customerId, key);
            if (!hash.equals(row.get("request_hash"))) {
                throw new ApiException(HttpStatus.CONFLICT, "KEY_REUSED", "Idempotency-Key used with a different body");
            }
            return ((Number) row.get("order_id")).longValue(); // same request: same order
        }
    }

    private long insert(long customerId, JsonNode body) {
        long restaurantId = body.path(body.has("restaurantId") ? "restaurantId" : "restaurant_id").asLong(0);
        var restaurant = jdbc.queryForList(
                "SELECT id FROM users WHERE id = ? AND role = 'restaurant' AND lat IS NOT NULL", restaurantId);
        if (restaurant.isEmpty()) {
            throw invalid("restaurant_id must be a restaurant with a location");
        }
        JsonNode items = body.path("items").isArray() ? body.get("items") : null;
        BigDecimal total = BigDecimal.ZERO;
        if (body.path("total").isNumber()) {
            total = body.get("total").decimalValue();
        } else if (items != null) {
            for (JsonNode item : items) {
                int qty = item.path("qty").asInt(item.path("quantity").asInt(1));
                total = total.add(item.path("price").decimalValue().multiply(BigDecimal.valueOf(qty)));
            }
        }
        if (total.signum() <= 0 || total.compareTo(new BigDecimal("99999999")) > 0) {
            throw invalid("total (or priced items) must be a positive amount");
        }
        // Delivery point: from the body, otherwise the customer's saved location
        JsonNode drop = body.has("drop") ? body.get("drop") : body.path("delivery_location");
        var saved = jdbc.queryForMap("SELECT lat, lng FROM users WHERE id = ?", customerId);
        Double lat = drop.path("lat").isNumber() ? (Double) drop.get("lat").asDouble() : (Double) saved.get("lat");
        Double lng = drop.path("lng").isNumber() ? (Double) drop.get("lng").asDouble() : (Double) saved.get("lng");
        if (lat == null || lng == null) {
            throw invalid("drop {lat, lng} is required");
        }
        BigDecimal amount = total;
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("INSERT INTO orders "
                    + "(customer_id, restaurant_id, items, total, drop_lat, drop_lng) VALUES (?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, customerId);
            ps.setLong(2, restaurantId);
            ps.setString(3, items == null ? "[]" : items.toString());
            ps.setBigDecimal(4, amount);
            ps.setDouble(5, lat);
            ps.setDouble(6, lng);
            return ps;
        }, keys);
        long id = keys.getKey().longValue();
        jdbc.update("INSERT INTO order_events (order_id, status) VALUES (?, 'PLACED')", id);
        return id;
    }

    public Map<String, Object> find(long orderId) {
        var rows = jdbc.queryForList("SELECT id, status, total, paid, customer_id, restaurant_id, rider_id, "
                + "drop_lat, drop_lng FROM orders WHERE id = ?", orderId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "No such order");
        }
        return rows.get(0);
    }

    // Only the people involved in an order (or an admin) may see it
    public Map<String, Object> findVisible(long orderId, long userId, String role) {
        var order = find(orderId);
        boolean involved = role.equals("admin") || same(order.get("customer_id"), userId)
                || same(order.get("restaurant_id"), userId) || same(order.get("rider_id"), userId);
        if (!involved) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Not your order");
        }
        return order;
    }

    public void changeStatus(long orderId, String to, long userId, String role) {
        tx.executeWithoutResult(status -> {
            jdbc.queryForList("SELECT id FROM orders WHERE id = ? FOR UPDATE", orderId); // one change at a time
            var order = findVisible(orderId, userId, role);
            String from = (String) order.get("status");
            if (!NEXT.get(from).contains(to)) {
                throw new ApiException(HttpStatus.CONFLICT, "ILLEGAL_TRANSITION", from + " cannot become " + to);
            }
            boolean allowed = role.equals("admin") || switch (to) {
                case "ACCEPTED", "READY" -> role.equals("restaurant");
                case "PICKED_UP", "DELIVERED" -> role.equals("rider");
                case "CANCELLED" -> (role.equals("customer") || role.equals("restaurant")) && !from.equals("READY");
                default -> false;
            };
            if (!allowed) {
                throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Your role cannot make this change");
            }
            if (to.equals("ACCEPTED") && !Boolean.TRUE.equals(order.get("paid"))) {
                throw new ApiException(HttpStatus.CONFLICT, "NOT_PAID", "Payment has not succeeded yet");
            }
            if (to.equals("PICKED_UP") && order.get("rider_id") == null) {
                throw new ApiException(HttpStatus.CONFLICT, "NO_RIDER", "No rider assigned yet");
            }
            jdbc.update("UPDATE orders SET status = ? WHERE id = ?", to, orderId);
            jdbc.update("INSERT INTO order_events (order_id, status) VALUES (?, ?)", orderId, to);
            if (to.equals("DELIVERED") || to.equals("CANCELLED")) {
                release(orderId, order.get("rider_id"));
            }
        });
        if (to.equals("READY")) {
            queue.add(orderId, 0); // after commit, so the worker sees READY
        }
    }

    // Give back the capacity held by the assigned rider or by an open offer
    private void release(long orderId, Object riderId) {
        if (riderId != null) {
            jdbc.update("UPDATE users SET active_orders = active_orders - 1 WHERE id = ?", riderId);
        }
        var open = jdbc.queryForList("SELECT id, rider_id FROM offers WHERE order_id = ? AND status = 'PENDING'", orderId);
        for (var offer : open) {
            jdbc.update("UPDATE offers SET status = 'EXPIRED' WHERE id = ?", offer.get("id"));
            jdbc.update("UPDATE users SET active_orders = active_orders - 1 WHERE id = ?", offer.get("rider_id"));
        }
    }

    private static boolean same(Object column, long id) {
        return column != null && ((Number) column).longValue() == id;
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR", message);
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
