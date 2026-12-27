package com.tomatolive;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tomatolive.auth.UserRepository;
import com.tomatolive.dispatch.DispatchService;
import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

// Needs MySQL and Redis running
@SpringBootTest(properties = {"app.jwt-secret=test-secret-test-secret-test-secret-1234", "app.webhook-secret=test"})
class DispatchRaceTest {
    @Autowired UserRepository users;
    @Autowired DispatchService dispatch;
    @Autowired JdbcTemplate jdbc;

    @Test
    void twentyParallelAcceptsAssignOneRiderOnce() throws Exception {
        long customer = users.insert("customer", null, null, 0.0, 0.0, 0);
        long restaurant = users.insert("restaurant", null, null, 0.0, 0.0, 0);
        long rider = users.insert("rider", null, null, 0.0, 0.0, 2);
        jdbc.update("UPDATE users SET active_orders = 1 WHERE id = ?", rider);
        // PLACED first so the background worker leaves it alone while we set up the offer
        jdbc.update("INSERT INTO orders (customer_id, restaurant_id, items, total, drop_lat, drop_lng) "
                + "VALUES (?, ?, '[]', 10, 0, 0)", customer, restaurant);
        long order = jdbc.queryForObject("SELECT MAX(id) FROM orders WHERE customer_id = ?", Long.class, customer);
        jdbc.update("INSERT INTO offers (order_id, rider_id, expires_at) VALUES (?, ?, NOW(3) + INTERVAL 30 SECOND)",
                order, rider);
        long offer = jdbc.queryForObject("SELECT id FROM offers WHERE order_id = ?", Long.class, order);
        jdbc.update("UPDATE orders SET status = 'READY' WHERE id = ?", order);

        var pool = Executors.newFixedThreadPool(20);
        var calls = new ArrayList<Callable<Boolean>>();
        for (int i = 0; i < 20; i++) {
            calls.add(() -> {
                dispatch.accept(rider, offer);
                return true;
            });
        }
        for (Future<Boolean> result : pool.invokeAll(calls)) {
            result.get(); // retries of an accepted offer succeed without assigning again
        }
        pool.shutdown();

        assertEquals(rider, jdbc.queryForObject("SELECT rider_id FROM orders WHERE id = ?", Long.class, order));
        assertEquals(1, jdbc.queryForObject("SELECT active_orders FROM users WHERE id = ?", Integer.class, rider));
    }
}
