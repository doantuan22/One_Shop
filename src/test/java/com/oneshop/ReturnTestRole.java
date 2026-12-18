package com.oneshop;

import org.springframework.jdbc.core.JdbcTemplate;

/** Temporarily switch a fixture user so the same identity can be exercised across a role change. */
final class ReturnTestRole implements AutoCloseable {
    private final JdbcTemplate jdbc;
    private final String email;
    private final long original;

    ReturnTestRole(JdbcTemplate jdbc, String email, String role) {
        this.jdbc = jdbc;
        this.email = email;
        original = jdbc.queryForObject("select role_id from users where email = ?", Long.class, email);
        jdbc.update("update users set role_id = (select role_id from roles where name = ?) where email = ?", role, email);
    }

    @Override
    public void close() {
        jdbc.update("update users set role_id = ? where email = ?", original, email);
    }
}
