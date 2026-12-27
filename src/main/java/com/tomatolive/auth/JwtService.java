package com.tomatolive.auth;

import com.tomatolive.error.ApiException;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class JwtService {
    private final SecretKey key;

    public JwtService(@Value("${app.jwt-secret}") String secret) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    public String create(long userId, String role) {
        return Jwts.builder()
                .subject(Long.toString(userId))
                .claim("role", role)
                .expiration(Date.from(Instant.now().plus(Duration.ofHours(24))))
                .signWith(key)
                .compact();
    }

    public record Caller(long id, String role) {}

    public Caller require(String header) { // any logged-in user
        if (header == null || !header.startsWith("Bearer ")) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Missing bearer token");
        }
        try {
            Claims claims = Jwts.parser().verifyWith(key).build()
                    .parseSignedClaims(header.substring(7)).getPayload(); // checks signature and expiry
            return new Caller(Long.parseLong(claims.getSubject()), claims.get("role", String.class));
        } catch (JwtException | IllegalArgumentException e) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Invalid or expired token");
        }
    }

    public long requireRole(String header, String... roles) {
        Caller caller = require(header);
        if (!Arrays.asList(roles).contains(caller.role())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Your role cannot do this");
        }
        return caller.id();
    }
}
