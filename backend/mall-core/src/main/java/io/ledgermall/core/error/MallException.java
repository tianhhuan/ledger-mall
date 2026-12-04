package io.ledgermall.core.error;

import java.util.Objects;

/**
 * Domain exception with zero HTTP or Vert.x Web dependencies.
 */
public final class MallException extends RuntimeException {
    private final MallErrorCode code;
    private final String field;

    public MallException(MallErrorCode code, String message) {
        this(code, null, message);
    }

    public MallException(MallErrorCode code, String field, String message) {
        super(message);
        this.code = Objects.requireNonNull(code, "code");
        this.field = field;
    }

    public MallErrorCode code() {
        return code;
    }

    public String field() {
        return field;
    }
}
