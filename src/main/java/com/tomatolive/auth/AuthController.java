package com.tomatolive.auth;

import com.tomatolive.error.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    public record RegisterBody(
            @NotBlank @Email @Size(max = 200) String email,
            @NotNull @Size(min = 8, max = 72) @Pattern(regexp = "\\p{ASCII}*") String password,
            @NotNull @Pattern(regexp = "customer|restaurant|rider") String role,
            @DecimalMin("-90") @DecimalMax("90") Double lat,
            @DecimalMin("-180") @DecimalMax("180") Double lng) {}

    public record LoginBody(@NotBlank String email, @NotNull @Size(max = 72) String password) {}

    public record TokenResponse(long id, String token) {}

    private final UserRepository users;
    private final JdbcTemplate jdbc;
    private final JwtService jwt;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    public AuthController(UserRepository users, JdbcTemplate jdbc, JwtService jwt) {
        this.users = users;
        this.jdbc = jdbc;
        this.jwt = jwt;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public TokenResponse register(@Valid @RequestBody RegisterBody body) {
        int capacity = body.role().equals("rider") ? 2 : 0;
        try {
            long id = users.insert(body.role(), body.email().toLowerCase(), encoder.encode(body.password()),
                    body.lat(), body.lng(), capacity);
            return new TokenResponse(id, jwt.create(id, body.role()));
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "This email is already registered");
        }
    }

    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginBody body) {
        var rows = jdbc.queryForList("SELECT id, role, password_hash FROM users WHERE email = ?",
                body.email().toLowerCase());
        if (rows.isEmpty() || !encoder.matches(body.password(), (String) rows.get(0).get("password_hash"))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Wrong email or password");
        }
        long id = ((Number) rows.get(0).get("id")).longValue();
        return new TokenResponse(id, jwt.create(id, (String) rows.get(0).get("role")));
    }
}
