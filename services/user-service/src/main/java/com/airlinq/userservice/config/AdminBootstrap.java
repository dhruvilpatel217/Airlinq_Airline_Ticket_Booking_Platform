package com.airlinq.userservice.config;

import com.airlinq.userservice.entity.User;
import com.airlinq.userservice.enums.Role;
import com.airlinq.userservice.enums.UserStatus;
import com.airlinq.userservice.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class AdminBootstrap {
    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final String email;
    private final String username;
    private final String password;

    public AdminBootstrap(UserRepository userRepository, PasswordEncoder passwordEncoder,
                          @Value("${admin.bootstrap.email:}") String email,
                          @Value("${admin.bootstrap.username:}") String username,
                          @Value("${admin.bootstrap.password:}") String password) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.email = email.trim().toLowerCase();
        this.username = username.trim().toLowerCase();
        this.password = password;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void createAdminIfMissing() {
        if (email.isEmpty() || username.isEmpty() || password.isBlank()) return;
        if (password.length() < 8) {
            log.warn("ADMIN_BOOTSTRAP_PASSWORD is shorter than 8 characters; bootstrap admin not created");
            return;
        }
        if (userRepository.existsByEmail(email) || userRepository.existsByUsername(username)) {
            log.info("Bootstrap admin '{}' already exists; nothing to do", username);
            return;
        }
        try {
            userRepository.save(User.builder()
                    .name("Platform Admin")
                    .email(email)
                    .username(username)
                    .password(passwordEncoder.encode(password))
                    .role(Role.SYSTEM_ADMIN)
                    .status(UserStatus.ACTIVE)
                    .build());
            log.info("Bootstrap admin '{}' created", username);
        } catch (DataIntegrityViolationException createdConcurrently) {
            log.info("Bootstrap admin '{}' was created by another instance", username);
        }
    }
}
