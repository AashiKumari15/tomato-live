package com.tomatolive.support;

import com.tomatolive.order.OrderService;
import com.tomatolive.rider.LocationService;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

// The only facts the AI may use. Both tools read the database; neither takes an id from the model.
@Component
public class OrderTools {
    private final OrderService orders;
    private final LocationService locations;
    private final JdbcTemplate jdbc;

    public OrderTools(OrderService orders, LocationService locations, JdbcTemplate jdbc) {
        this.orders = orders;
        this.locations = locations;
        this.jdbc = jdbc;
    }

    public Map<String, Object> getOrder(long orderId) {
        var order = orders.find(orderId);
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("order_id", orderId);
        facts.put("status", order.get("status"));
        facts.put("paid", order.get("paid"));
        facts.put("rider_assigned", order.get("rider_id") != null);
        if (order.get("rider_id") != null) {
            facts.put("rider_online", locations.position(((Number) order.get("rider_id")).longValue()) != null);
        }
        facts.put("minutes_since_placed", minutesSince(orderId, "PLACED"));
        facts.put("minutes_in_current_status", minutesSince(orderId, (String) order.get("status")));
        return facts;
    }

    // Rule-based classification, also used by the ops report
    public String delayReason(long orderId) {
        var order = orders.find(orderId);
        String status = (String) order.get("status");
        long minutes = minutesSince(orderId, status);
        return switch (status) {
            case "PLACED" -> !Boolean.TRUE.equals(order.get("paid")) ? "AWAITING_PAYMENT"
                    : minutes > 5 ? "RESTAURANT_SLOW_TO_ACCEPT" : "NOT_DELAYED";
            case "ACCEPTED" -> minutes > 20 ? "KITCHEN_DELAY" : "NOT_DELAYED";
            case "READY" -> order.get("rider_id") == null
                    ? (minutes >= 2 ? "NO_RIDER_AVAILABLE" : "NOT_DELAYED")
                    : (minutes > 10 ? "RIDER_SLOW_TO_PICK_UP" : "NOT_DELAYED");
            case "PICKED_UP" -> minutes > 30 ? "SLOW_DELIVERY" : "NOT_DELAYED";
            default -> "NOT_APPLICABLE";
        };
    }

    private long minutesSince(long orderId, String status) {
        Long minutes = jdbc.queryForObject("SELECT COALESCE(MAX(TIMESTAMPDIFF(MINUTE, at, NOW(3))), 0) "
                + "FROM order_events WHERE order_id = ? AND status = ?", Long.class, orderId, status);
        return minutes == null ? 0 : minutes;
    }
}
