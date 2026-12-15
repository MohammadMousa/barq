package com.barq.auth.telegram;

import com.barq.audit.AuditService;
import com.barq.auth.AuthResponse;
import com.barq.auth.Role;
import com.barq.auth.SessionService;
import com.barq.auth.UserRepository;
import com.barq.common.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Turns a proven phone number into a session, registering on first use.
@Service
public class TelegramAccounts {

    private final UserRepository users;
    private final SessionService sessions;
    private final AuditService audit;

    public TelegramAccounts(UserRepository users, SessionService sessions, AuditService audit) {
        this.users = users;
        this.sessions = sessions;
        this.audit = audit;
    }

    @Transactional
    public AuthResponse signIn(TelegramSignInService.Proven proven, String appVersion) {
        var user = users.findByPhone(proven.phone())
            .orElseGet(() -> users.createByPhone(proven.phone(), name(proven), proven.language()));
        if (users.hasRole(user.id(), Role.ADMIN))
            throw new ApiException(403, "ACCOUNT_NOT_ALLOWED", "This account cannot sign in by phone");
        if (!user.active()) throw new ApiException(403, "ACCOUNT_SUSPENDED", "This account is suspended");
        boolean added = users.addRole(user.id(), proven.role());
        if (added) audit.record(user.id(), "ROLE_REGISTERED", proven.role().name());
        String token = sessions.create(user.id(), proven.role(), appVersion);
        return new AuthResponse(token, AuthResponse.Me.of(user, proven.role()), added);
    }

    private static String name(TelegramSignInService.Proven p) {
        String full = ((p.firstName() == null ? "" : p.firstName()) + " " + (p.lastName() == null ? "" : p.lastName())).trim();
        return full.isEmpty() ? null : full;
    }
}
