package com.tomatolive.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomatolive.auth.JwtService;
import com.tomatolive.error.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/orders")
public class OrderController {
    public record StatusBody(@NotNull String status) {}

    private final OrderService orders;
    private final JwtService jwt;

    public OrderController(OrderService orders, JwtService jwt) {
        this.orders = orders;
        this.jwt = jwt;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@RequestBody JsonNode body,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestHeader(value = "Authorization", required = false) String auth) {
        long customer = jwt.requireRole(auth, "customer");
        if (key == null || key.isBlank() || key.length() > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "Send an Idempotency-Key header");
        }
        return orders.find(orders.create(customer, key, body));
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable long id,
            @RequestHeader(value = "Authorization", required = false) String auth) {
        var caller = jwt.require(auth);
        return orders.findVisible(id, caller.id(), caller.role());
    }

    @PostMapping("/{id}/status")
    public Map<String, Object> status(@PathVariable long id, @Valid @RequestBody StatusBody body,
            @RequestHeader(value = "Authorization", required = false) String auth) {
        var caller = jwt.require(auth);
        orders.changeStatus(id, body.status(), caller.id(), caller.role());
        return orders.find(id);
    }
}
