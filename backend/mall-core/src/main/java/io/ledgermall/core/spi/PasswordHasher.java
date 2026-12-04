package io.ledgermall.core.spi;

import io.vertx.core.Future;

/**
 * Minimal password hashing port isolating mall-core from BCrypt and threading infrastructure.
 */
public interface PasswordHasher {
    Future<String> hash(String rawPassword);

    Future<Boolean> matches(String rawPassword, String encodedHash);
}
