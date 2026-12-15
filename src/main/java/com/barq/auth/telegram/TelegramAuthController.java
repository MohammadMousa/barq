package com.barq.auth.telegram;

import com.barq.auth.AuthResponse;
import com.barq.auth.Role;
import com.barq.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

// Public: the two calls an app makes to sign in by phone.
@RestController
@RequestMapping("/api/auth/telegram")
public class TelegramAuthController {

    public record StartRequest(String app, String language, String phone) {}

    public record VerifyRequest(String requestId, String code, String appVersion) {}

    private final TelegramSignInService signIn;
    private final TelegramAccounts accounts;

    public TelegramAuthController(TelegramSignInService signIn, TelegramAccounts accounts) {
        this.signIn = signIn;
        this.accounts = accounts;
    }

    @PostMapping("/start")
    public TelegramSignInService.Started start(@RequestBody StartRequest request, HttpServletRequest http) {
        Role role = "CUSTOMER".equals(request.app()) ? Role.CUSTOMER
            : "DRIVER".equals(request.app()) ? Role.DRIVER : null;
        if (role == null) throw ApiException.invalid("app must be CUSTOMER or DRIVER");
        return signIn.start(role, request.language(), request.phone(), http.getRemoteAddr());
    }

    @PostMapping("/verify")
    public AuthResponse verify(@RequestBody VerifyRequest request) {
        return accounts.signIn(signIn.verify(request.requestId(), request.code()), request.appVersion());
    }
}
