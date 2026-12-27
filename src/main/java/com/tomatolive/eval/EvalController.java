package com.tomatolive.eval;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.auth.JwtService;
import com.tomatolive.auth.UserRepository;
import com.tomatolive.rider.LocationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "app.eval-mode", havingValue = "true")
public class EvalController {
    public record Point(@NotNull Double lat, @NotNull Double lng) {}

    public record ActorsBody(
            @Min(0) @Max(1000) int riders,
            @Min(0) @Max(1000) int restaurants,
            @Min(0) @Max(1000) int customers,
            @NotNull @Valid Point near,
            @JsonProperty("rider_capacity") @Min(1) @Max(10) Integer riderCapacity) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Actor(long id, String token, Integer capacity) {}

    public record ActorsResponse(List<Actor> riders, List<Actor> restaurants, List<Actor> customers) {}

    private final UserRepository users;
    private final JwtService jwt;

    private final LocationService locations;

    public EvalController(UserRepository users, JwtService jwt, LocationService locations) {
        this.locations = locations;
        this.users = users;
        this.jwt = jwt;
    }

    @PostMapping("/api/eval/actors")
    @Transactional
    public ActorsResponse actors(@Valid @RequestBody ActorsBody body) {
        int capacity = body.riderCapacity() == null ? 2 : body.riderCapacity();
        return new ActorsResponse(
                create("rider", body.riders(), body.near(), capacity),
                create("restaurant", body.restaurants(), body.near(), 0),
                create("customer", body.customers(), body.near(), 0));
    }

    private List<Actor> create(String role, int count, Point near, int capacity) {
        var random = ThreadLocalRandom.current();
        return IntStream.range(0, count).mapToObj(i -> {
            double lat = near.lat() + random.nextDouble(-0.01, 0.01);
            double lng = near.lng() + random.nextDouble(-0.01, 0.01);
            long id = users.insert(role, null, null, lat,
                    lng, capacity);
            if (role.equals("rider")) {
                locations.ping(id, lat, lng); // new test riders start online
            }
            return new Actor(id, jwt.create(id, role), role.equals("rider") ? capacity : null);
        }).toList();
    }
}
