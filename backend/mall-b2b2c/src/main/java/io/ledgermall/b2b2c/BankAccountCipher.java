package io.ledgermall.b2b2c;

import io.adminplatform.infra.AesGcmCryptoService;
import java.util.Objects;

/**
 * AES-256-GCM cipher and masking helper for merchant settlement bank accounts.
 */
public final class BankAccountCipher {
    private final AesGcmCryptoService crypto;

    public BankAccountCipher(String base64MasterKey) {
        this.crypto = new AesGcmCryptoService(base64MasterKey);
    }

    public String encrypt(String plainAccount) {
        if (plainAccount == null || plainAccount.isBlank()) {
            throw new B2b2cException(B2b2cErrorCode.INVALID_ARGUMENT,
                    "settlementBankAccountNo", "settlementBankAccountNo is required");
        }
        AesGcmCryptoService.Encrypted encrypted = crypto.encrypt(plainAccount.strip());
        return "v" + encrypted.keyVersion() + ":" + encrypted.iv() + ":" + encrypted.ciphertext();
    }

    public String decrypt(String encodedCipher) {
        Objects.requireNonNull(encodedCipher, "encodedCipher");
        String[] parts = encodedCipher.split(":", 3);
        if (parts.length != 3 || !parts[0].startsWith("v")) {
            throw new IllegalStateException("Malformed bank account cipher envelope");
        }
        return crypto.decrypt(parts[2], parts[1]);
    }

    public static String mask(String plainAccount) {
        if (plainAccount == null || plainAccount.isBlank()) {
            return "****";
        }
        String trimmed = plainAccount.strip();
        if (trimmed.length() < 8) {
            return "****";
        }
        return trimmed.substring(0, 4) + " **** **** " + trimmed.substring(trimmed.length() - 4);
    }
}
