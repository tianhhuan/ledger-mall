package io.ledgermall.b2b2c;

import java.util.Objects;

/**
 * Domain exception for mall-b2b2c operations.
 */
public final class B2b2cException extends RuntimeException {
    private final B2b2cErrorCode code;
    private final String field;

    public B2b2cException(B2b2cErrorCode code, String message) {
        this(code, null, message);
    }

    public B2b2cException(B2b2cErrorCode code, String field, String message) {
        super(Objects.requireNonNull(message, "message"));
        this.code = Objects.requireNonNull(code, "code");
        this.field = field;
    }

    public B2b2cErrorCode code() {
        return code;
    }

    public String field() {
        return field;
    }
}
