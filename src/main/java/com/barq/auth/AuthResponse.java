package com.barq.auth;

// The answer to every successful sign-in.
public record AuthResponse(String token, Me user, boolean newAccount) {

    public record Me(long id, Role role, String phone, String username, String fullName, String language) {
        public static Me of(UserRepository.User u, Role role) {
            return new Me(u.id(), role, u.phone(), u.username(), u.fullName(), u.language());
        }
    }
}
