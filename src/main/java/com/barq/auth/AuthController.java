package com.barq.auth;

import com.barq.audit.AuditService;
import com.barq.common.ApiException;
import com.barq.common.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.Locale;
import java.util.Set;

@RestController
@RequestMapping("/api")
public class AuthController {

    public record LoginRequest(String username, String password, String appVersion) {}

    public record ProfileRequest(String fullName, String language) {}

    @org.springframework.beans.factory.annotation.Value("${barq.audit.sign-ins:true}")
    private boolean auditSignIns;

    // Every attempt counts; a right password clears the username's count.
    // Both limits can be raised for a deployment where one address logs in often.
    @org.springframework.beans.factory.annotation.Value("${barq.auth.login-attempts-per-username:5}")
    private int perUsernameMax;
    @org.springframework.beans.factory.annotation.Value("${barq.auth.login-attempts-per-address:20}")
    private int perAddressMax;
    private RateLimiter perUsername = new RateLimiter(5, Duration.ofMinutes(15));
    private RateLimiter perAddress = new RateLimiter(20, Duration.ofMinutes(15));

    @jakarta.annotation.PostConstruct
    void limits() {
        perUsername = new RateLimiter(perUsernameMax, Duration.ofMinutes(15));
        perAddress = new RateLimiter(perAddressMax, Duration.ofMinutes(15));
    }

    private final UserRepository users;
    private final SessionService sessions;
    private final BCryptPasswordEncoder encoder;
    private final AuditService audit;
    private final String dummyHash;

    public AuthController(UserRepository users, SessionService sessions, BCryptPasswordEncoder encoder, AuditService audit) {
        this.users = users;
        this.sessions = sessions;
        this.encoder = encoder;
        this.audit = audit;
        this.dummyHash = encoder.encode("no such user");
    }

    // Administrators only. Customers and drivers use /api/auth/telegram.
    @PostMapping("/auth/login")
    public AuthResponse login(@RequestBody LoginRequest request, HttpServletRequest http) {
        if (request.username() == null || request.password() == null) throw ApiException.invalid("username and password are required");
        String username = request.username().trim();
        String key = username.toLowerCase(Locale.ROOT);
        perUsername.purge();
        perAddress.purge();
        long wait = perAddress.acquire(http.getRemoteAddr());
        if (wait == 0) wait = perUsername.acquire(key);
        if (wait > 0) throw ApiException.tooMany(wait);

        var user = users.findByUsername(username).filter(u -> u.passwordHash() != null && users.hasRole(u.id(), Role.ADMIN));
        // Compares even for an unknown name, so timing does not reveal which names exist.
        boolean matches = encoder.matches(request.password(), user.map(UserRepository.User::passwordHash).orElse(dummyHash));
        if (user.isEmpty() || !matches || !user.get().active())
            throw new ApiException(401, "INVALID_CREDENTIALS", "Wrong username or password");

        perUsername.reset(key);
        String token = sessions.create(user.get().id(), Role.ADMIN, request.appVersion());
        if (auditSignIns) audit.record(user.get().id(), "ADMIN_LOGIN", null);
        return new AuthResponse(token, AuthResponse.Me.of(user.get(), Role.ADMIN), false);
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<Void> logout(@RequestHeader(value = "Authorization", required = false) String auth) {
        sessions.end(sessions.require(auth));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public AuthResponse.Me me(@RequestHeader(value = "Authorization", required = false) String auth) {
        var session = sessions.require(auth);
        return AuthResponse.Me.of(users.get(session.userId()), session.role());
    }

    @PutMapping("/me")
    public AuthResponse.Me update(@RequestHeader(value = "Authorization", required = false) String auth,
                                  @RequestBody ProfileRequest request) {
        var session = sessions.require(auth);
        var user = users.get(session.userId());
        String name = request.fullName() == null ? user.fullName() : request.fullName().trim();
        String language = request.language() == null ? user.language() : request.language();
        if (name != null && (name.isEmpty() || name.length() > 200)) throw ApiException.invalid("fullName must be 1-200 characters");
        if (!Set.of("en", "ar").contains(language)) throw ApiException.invalid("language must be en or ar");
        users.updateProfile(user.id(), name, language);
        return AuthResponse.Me.of(users.get(user.id()), session.role());
    }
}
