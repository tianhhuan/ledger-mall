package io.ledgermall.core.spi;

/**
 * Structured delivery failure thrown by external {@link NotificationChannelSender} implementations.
 */
public final class NotificationDeliveryException extends RuntimeException {

    private final String errorCode;
    private final boolean retryable;

    public NotificationDeliveryException(String errorCode, String message, boolean retryable) {
        super(message);
        this.errorCode = errorCode == null || errorCode.isBlank() ? "DELIVERY_FAILED" : errorCode.trim();
        this.retryable = retryable;
    }

    public NotificationDeliveryException(String errorCode, String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode == null || errorCode.isBlank() ? "DELIVERY_FAILED" : errorCode.trim();
        this.retryable = retryable;
    }

    public String errorCode() {
        return errorCode;
    }

    public boolean retryable() {
        return retryable;
    }
}
