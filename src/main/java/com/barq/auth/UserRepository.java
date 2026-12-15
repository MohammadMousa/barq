package com.barq.auth;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class UserRepository {

    public record User(long id, String phone, String username, String passwordHash, String fullName, String language, String status) {
        public boolean active() { return "ACTIVE".equals(status); }
    }

    private static final RowMapper<User> MAPPER = (rs, i) -> new User(rs.getLong("id"), rs.getString("phone"),
        rs.getString("username"), rs.getString("password_hash"), rs.getString("full_name"),
        rs.getString("language"), rs.getString("status"));

    private final JdbcTemplate jdbc;

    public UserRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public User get(long id) {
        return jdbc.queryForObject("SELECT * FROM users WHERE id = ?", MAPPER, id);
    }

    public Optional<User> findByPhone(String phone) {
        return jdbc.query("SELECT * FROM users WHERE phone = ?", MAPPER, phone).stream().findFirst();
    }

    public Optional<User> findByUsername(String username) {
        return jdbc.query("SELECT * FROM users WHERE username = ?", MAPPER, username).stream().findFirst();
    }

    // Safe when two sign-ins for one new number arrive together.
    public User createByPhone(String phone, String fullName, String language) {
        jdbc.update("INSERT INTO users (phone, full_name, language) VALUES (?,?,?) ON DUPLICATE KEY UPDATE phone = phone",
            phone, fullName, language);
        return findByPhone(phone).orElseThrow();
    }

    public long createAdmin(String username, String passwordHash) {
        jdbc.update("INSERT INTO users (username, password_hash) VALUES (?,?)", username, passwordHash);
        long id = findByUsername(username).orElseThrow().id();
        addRole(id, Role.ADMIN);
        return id;
    }

    public boolean hasRole(long userId, Role role) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM user_roles WHERE user_id = ? AND role = ?",
            Integer.class, userId, role.name());
        return n != null && n > 0;
    }

    // True when the role is new to this user.
    public boolean addRole(long userId, Role role) {
        return jdbc.update("INSERT IGNORE INTO user_roles (user_id, role) VALUES (?,?)", userId, role.name()) > 0;
    }

    public boolean anyAdmin() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM user_roles WHERE role = 'ADMIN'", Integer.class);
        return n != null && n > 0;
    }

    public void updateProfile(long id, String fullName, String language) {
        jdbc.update("UPDATE users SET full_name = ?, language = ? WHERE id = ?", fullName, language, id);
    }
}
