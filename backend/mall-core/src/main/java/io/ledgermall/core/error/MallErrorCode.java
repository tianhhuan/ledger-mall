package io.ledgermall.core.error;

/**
 * Transport-agnostic domain error codes for mall-core.
 */
public enum MallErrorCode {
    INVALID_ARGUMENT,
    MEMBER_MOBILE_EXISTS,
    INVALID_CREDENTIALS,
    MEMBER_NOT_FOUND,
    MEMBER_FROZEN,
    MERCHANT_SCOPE_DENIED,
    MERCHANT_NOT_FOUND,
    UNBALANCED_SETTLEMENT,
    PROMO_ALLOCATION_MISMATCH,
    CONFLICT
}
