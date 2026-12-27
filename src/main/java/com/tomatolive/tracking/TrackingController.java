package com.tomatolive.tracking;

import com.tomatolive.auth.JwtService;
import com.tomatolive.order.OrderService;
import com.tomatolive.rider.Geo;
import com.tomatolive.rider.LocationService;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

// Server-Sent Events: one long HTTP response on which the server keeps writing updates
@RestController
public class TrackingController {
    private static final double METRES_PER_SECOND = 5.5; // about 20 km/h in city traffic

    private final Map<Long, List<SseEmitter>> subscribers = new ConcurrentHashMap<>();
    private final OrderService orders;
    private final LocationService locations;
    private final JwtService jwt;
    private final JdbcTemplate jdbc;

    public TrackingController(OrderService orders, LocationService locations, JwtService jwt, JdbcTemplate jdbc) {
        this.orders = orders;
        this.locations = locations;
        this.jwt = jwt;
        this.jdbc = jdbc;
    }

    @GetMapping(value = "/api/orders/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter track(@PathVariable long id,
            @RequestHeader(value = "Authorization", required = false) String auth,
            @RequestParam(required = false) String token) { // browsers' EventSource cannot send headers
        var caller = jwt.require(auth != null || token == null ? auth : "Bearer " + token);
        orders.findVisible(id, caller.id(), caller.role());
        SseEmitter emitter = new SseEmitter(30 * 60 * 1000L);
        subscribers.computeIfAbsent(id, k -> new CopyOnWriteArrayList<>()).add(emitter);
        emitter.onCompletion(() -> remove(id, emitter));
        emitter.onTimeout(() -> remove(id, emitter));
        emitter.onError(e -> remove(id, emitter));
        send(id, emitter, snapshot(id)); // first update immediately
        return emitter;
    }

    @Scheduled(fixedDelay = 2000)
    public void broadcast() {
        subscribers.forEach((orderId, list) -> {
            var update = snapshot(orderId);
            list.forEach(emitter -> send(orderId, emitter, update));
        });
    }

    private Map<String, Object> snapshot(long orderId) {
        var order = orders.find(orderId);
        String status = (String) order.get("status");
        Map<String, Object> update = new LinkedHashMap<>();
        update.put("order_id", orderId);
        update.put("status", status);
        Object riderId = order.get("rider_id");
        if (riderId == null || status.equals("DELIVERED") || status.equals("CANCELLED")) {
            return update;
        }
        double[] rider = locations.position(((Number) riderId).longValue());
        if (rider == null) {
            return update; // never invent a position
        }
        update.put("rider", Map.of("lat", rider[0], "lng", rider[1]));
        double dropLat = ((Number) order.get("drop_lat")).doubleValue();
        double dropLng = ((Number) order.get("drop_lng")).doubleValue();
        double metres;
        if (status.equals("PICKED_UP")) {
            metres = Geo.metres(rider[0], rider[1], dropLat, dropLng);
        } else { // rider still has to reach the restaurant first
            var shop = jdbc.queryForMap("SELECT lat, lng FROM users WHERE id = ?", order.get("restaurant_id"));
            double lat = (Double) shop.get("lat");
            double lng = (Double) shop.get("lng");
            metres = Geo.metres(rider[0], rider[1], lat, lng) + Geo.metres(lat, lng, dropLat, dropLng);
        }
        update.put("eta_seconds", Math.round(metres / METRES_PER_SECOND));
        return update;
    }

    private void send(long orderId, SseEmitter emitter, Map<String, Object> update) {
        try {
            emitter.send(SseEmitter.event().name("update").data(update, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            remove(orderId, emitter); // client went away
        }
    }

    private void remove(long orderId, SseEmitter emitter) {
        var list = subscribers.get(orderId);
        if (list != null) {
            list.remove(emitter);
        }
    }
}
