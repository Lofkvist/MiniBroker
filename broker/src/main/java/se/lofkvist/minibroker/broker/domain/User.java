package se.lofkvist.minibroker.broker.domain;

import java.time.Instant;

// Snapshot of a "users" row. passwordHash is BCrypt output, never the password.
public record User(long userId,
        String username,
        String passwordHash,
        Role role,
        Instant createdAt) {
}
