package com.tomatolive.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

// Creates one test login per role when DEMO_PASSWORD is set
@Component
public class DemoSeeder implements ApplicationRunner {
    private final UserRepository users;
    private final String password;

    public DemoSeeder(UserRepository users, @Value("${app.demo-password}") String password) {
        this.users = users;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (password.isBlank()) {
            return;
        }
        for (String role : new String[] {"customer", "restaurant", "rider", "admin"}) {
            try {
                users.insert(role, role + "@demo.tomato", new BCryptPasswordEncoder().encode(password),
                        12.97, 77.59, role.equals("rider") ? 2 : 0);
            } catch (DuplicateKeyException alreadyThere) {
                // created on an earlier start: keep its password in step with DEMO_PASSWORD
                users.updatePassword(role + "@demo.tomato", new BCryptPasswordEncoder().encode(password));
            }
        }
    }
}
