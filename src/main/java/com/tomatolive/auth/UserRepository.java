package com.tomatolive.auth;

import java.sql.PreparedStatement;
import java.sql.Statement;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {
    private final JdbcTemplate jdbc;

    public UserRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void updatePassword(String email, String passwordHash) {
        jdbc.update("UPDATE users SET password_hash = ? WHERE email = ?", passwordHash, email);
    }

    public long insert(String role, String email, String passwordHash, Double lat, Double lng, int capacity) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO users (role, email, password_hash, lat, lng, capacity) VALUES (?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, role);
            ps.setString(2, email);
            ps.setString(3, passwordHash);
            ps.setObject(4, lat);
            ps.setObject(5, lng);
            ps.setInt(6, capacity);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }
}
