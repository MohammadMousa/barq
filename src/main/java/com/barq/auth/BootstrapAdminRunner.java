package com.barq.auth;

import com.barq.audit.AuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

// Creates the first administrator of a new install. Does nothing once one exists.
@Component
public class BootstrapAdminRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminRunner.class);

    private final UserRepository users;
    private final BCryptPasswordEncoder encoder;
    private final AuditService audit;
    private final String username;
    private final String password;

    public BootstrapAdminRunner(UserRepository users, BCryptPasswordEncoder encoder, AuditService audit,
                                @Value("${barq.bootstrap-admin.username:}") String username,
                                @Value("${barq.bootstrap-admin.password:}") String password) {
        this.users = users;
        this.encoder = encoder;
        this.audit = audit;
        this.username = username.trim();
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (username.isEmpty() || password.isEmpty() || users.anyAdmin()) return;
        if (password.length() < 8) {
            log.warn("First administrator not created: the password must be at least 8 characters");
            return;
        }
        long id = users.createAdmin(username, encoder.encode(password));
        audit.record(id, "ADMIN_BOOTSTRAPPED", username);
        log.info("First administrator '{}' created", username);
    }
}
