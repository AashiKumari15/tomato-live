package com.tomatolive.dispatch;

import com.tomatolive.error.ApiException;
import com.tomatolive.rider.LocationService;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

// Every method locks the ORDER row first, then touches offers and riders. One lock order avoids deadlocks.
@Service
public class DispatchService {
    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final DispatchQueue queue;
    private final LocationService locations;

    public DispatchService(JdbcTemplate jdbc, TransactionTemplate tx, DispatchQueue queue, LocationService locations) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.queue = queue;
        this.locations = locations;
    }

    @Scheduled(fixedDelay = 100) // the async worker: never runs inside an HTTP request
    public void work() {
        Long orderId;
        for (int i = 0; i < 100 && (orderId = queue.poll()) != null; i++) {
            try {
                dispatch(orderId);
            } catch (Exception e) {
                log.warn("Dispatch failed for order {}, retrying", orderId, e);
                queue.add(orderId, 1000);
            }
        }
    }

    private void dispatch(long orderId) {
        boolean noRider = Boolean.TRUE.equals(tx.execute(status -> {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT o.status, o.rider_id, u.lat, u.lng FROM orders o "
                    + "JOIN users u ON u.id = o.restaurant_id WHERE o.id = ? FOR UPDATE", orderId);
            if (rows.isEmpty() || !"READY".equals(rows.get(0).get("status")) || rows.get(0).get("rider_id") != null) {
                return false; // nothing to do
            }
            Integer pending = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM offers WHERE order_id = ? AND status = 'PENDING'", Integer.class, orderId);
            if (pending != null && pending > 0) {
                return false; // someone is already deciding
            }
            // Riders who let an offer expire in the last 2 minutes are skipped, so it moves to the next one
            var tried = new HashSet<>(jdbc.queryForList(
                    "SELECT rider_id FROM offers WHERE order_id = ? AND expires_at > NOW(3) - INTERVAL 2 MINUTE",
                    Long.class, orderId));
            double lat = ((Number) rows.get(0).get("lat")).doubleValue();
            double lng = ((Number) rows.get(0).get("lng")).doubleValue();
            for (long riderId : locations.nearest(lat, lng)) {
                if (tried.contains(riderId)) {
                    continue;
                }
                // Check and reserve capacity in ONE statement: two threads cannot both take the last slot
                int reserved = jdbc.update("UPDATE users SET active_orders = active_orders + 1 "
                        + "WHERE id = ? AND role = 'rider' AND active_orders < capacity", riderId);
                if (reserved == 1) {
                    jdbc.update("INSERT INTO offers (order_id, rider_id, expires_at) "
                            + "VALUES (?, ?, NOW(3) + INTERVAL 30 SECOND)", orderId, riderId);
                    return false;
                }
            }
            return true;
        }));
        if (noRider) {
            queue.add(orderId, 2000); // try again shortly
        }
    }

    public void accept(long riderId, long offerId) {
        tx.executeWithoutResult(status -> {
            var rows = jdbc.queryForList("SELECT order_id FROM offers WHERE id = ? AND rider_id = ?", offerId, riderId);
            if (rows.isEmpty()) {
                throw new ApiException(HttpStatus.NOT_FOUND, "OFFER_NOT_FOUND", "No such offer");
            }
            long orderId = ((Number) rows.get(0).get("order_id")).longValue();
            jdbc.queryForList("SELECT id FROM orders WHERE id = ? FOR UPDATE", orderId);
            String state = jdbc.queryForObject("SELECT status FROM offers WHERE id = ?", String.class, offerId);
            if ("ACCEPTED".equals(state)) {
                return; // a retried accept is harmless
            }
            // A late accept matches zero rows because the deadline is part of the condition
            int taken = jdbc.update("UPDATE offers SET status = 'ACCEPTED' "
                    + "WHERE id = ? AND status = 'PENDING' AND expires_at > NOW(3)", offerId);
            if (taken == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "OFFER_EXPIRED", "This offer is no longer open");
            }
            int assigned = jdbc.update("UPDATE orders SET rider_id = ? "
                    + "WHERE id = ? AND rider_id IS NULL AND status = 'READY'", riderId, orderId);
            if (assigned == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "ORDER_UNAVAILABLE", "Order cannot be assigned");
            }
        });
    }

    @Scheduled(fixedDelay = 1000)
    public void expireOffers() {
        var rows = jdbc.queryForList(
                "SELECT id, order_id, rider_id FROM offers WHERE status = 'PENDING' AND expires_at <= NOW(3)");
        for (var row : rows) {
            long orderId = ((Number) row.get("order_id")).longValue();
            tx.executeWithoutResult(status -> {
                jdbc.queryForList("SELECT id FROM orders WHERE id = ? FOR UPDATE", orderId);
                if (jdbc.update("UPDATE offers SET status = 'EXPIRED' WHERE id = ? AND status = 'PENDING'",
                        row.get("id")) == 1) {
                    jdbc.update("UPDATE users SET active_orders = active_orders - 1 WHERE id = ?", row.get("rider_id"));
                }
            });
            queue.add(orderId, 0); // offer it to the next rider
        }
    }

    // Safety net: if the app restarted or Redis lost the queue, find waiting orders again
    @Scheduled(fixedDelay = 10_000)
    public void requeueForgotten() {
        jdbc.queryForList("SELECT id FROM orders o WHERE status = 'READY' AND rider_id IS NULL AND NOT EXISTS "
                        + "(SELECT 1 FROM offers f WHERE f.order_id = o.id AND f.status = 'PENDING')", Long.class)
                .forEach(id -> queue.add(id, 0));
    }
}
