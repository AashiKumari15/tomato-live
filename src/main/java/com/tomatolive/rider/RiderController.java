package com.tomatolive.rider;

import com.tomatolive.auth.JwtService;
import com.tomatolive.dispatch.DispatchService;
import com.tomatolive.error.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/riders/{id}")
public class RiderController {
    public record Location(
            @NotNull @DecimalMin("-85") @DecimalMax("85") Double lat, // Redis GEO latitude limit
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {}

    private final JwtService jwt;
    private final LocationService locations;
    private final DispatchService dispatch;
    private final JdbcTemplate jdbc;

    public RiderController(JwtService jwt, LocationService locations, DispatchService dispatch, JdbcTemplate jdbc) {
        this.jwt = jwt;
        this.locations = locations;
        this.dispatch = dispatch;
        this.jdbc = jdbc;
    }

    // A rider may only act as themselves
    private void requireSelf(String header, long id) {
        if (jwt.requireRole(header, "rider") != id) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "This is not your rider id");
        }
    }

    @PostMapping("/location")
    public Map<String, Boolean> location(@PathVariable long id, @Valid @RequestBody Location body,
            @RequestHeader(value = "Authorization", required = false) String auth) {
        requireSelf(auth, id);
        locations.ping(id, body.lat(), body.lng());
        return Map.of("ok", true);
    }

    @GetMapping("/offers")
    public Map<String, List<Map<String, Object>>> offers(@PathVariable long id,
            @RequestHeader(value = "Authorization", required = false) String auth) {
        requireSelf(auth, id);
        return Map.of("offers", jdbc.queryForList("SELECT id AS offer_id, order_id FROM offers "
                + "WHERE rider_id = ? AND status = 'PENDING' AND expires_at > NOW(3)", id));
    }

    @PostMapping("/offers/{offerId}/accept")
    public Map<String, Boolean> accept(@PathVariable long id, @PathVariable long offerId,
            @RequestHeader(value = "Authorization", required = false) String auth) {
        requireSelf(auth, id);
        dispatch.accept(id, offerId);
        return Map.of("accepted", true);
    }
}
