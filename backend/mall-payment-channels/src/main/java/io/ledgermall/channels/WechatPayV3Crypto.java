package io.ledgermall.channels;

import io.ledgermall.channels.PaymentChannelConfigLoader.WechatPayConfig;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure JDK 21 JCA cryptographic primitives for WeChat Pay V3:
 * RSA-SHA256 request signing, PUB_KEY_ID_ priority + platform certificate serial dual-track verification,
 * JSAPI paySign, and AEAD_AES_256_GCM callback decryption.
 */
public final class WechatPayV3Crypto {
    public static final String HEADER_SIGNATURE = "Wechatpay-Signature";
    public static final String HEADER_TIMESTAMP = "Wechatpay-Timestamp";
    public static final String HEADER_NONCE = "Wechatpay-Nonce";
    public static final String HEADER_SERIAL = "Wechatpay-Serial";
    private static final String NONCE_ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final SecureRandom RANDOM = new SecureRandom();

    private WechatPayV3Crypto() {}

    public static String buildAuthorizationHeader(String method, String canonicalUrl, String body,
                                                  String mchId, String serialNo, PrivateKey privateKey) {
        String nonce = randomNonce(32);
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String payload = (body == null) ? "" : body;
        String message = method.toUpperCase(Locale.ROOT) + "\n"
                + canonicalUrl + "\n"
                + timestamp + "\n"
                + nonce + "\n"
                + payload + "\n";
        String signature = signSha256WithRsa(message, privateKey);
        return String.format(Locale.ROOT,
                "WECHATPAY2-SHA256-RSA2048 mchid=\"%s\",nonce_str=\"%s\",signature=\"%s\",timestamp=\"%s\",serial_no=\"%s\"",
                mchId, nonce, signature, timestamp, serialNo);
    }

    public static Map<String, Object> signJsapiPayParams(String appId, String prepayId, PrivateKey privateKey) {
        String timeStamp = Long.toString(Instant.now().getEpochSecond());
        String nonceStr = randomNonce(32);
        String pkg = "prepay_id=" + prepayId;
        String message = appId + "\n" + timeStamp + "\n" + nonceStr + "\n" + pkg + "\n";
        String paySign = signSha256WithRsa(message, privateKey);
        var map = new LinkedHashMap<String, Object>();
        map.put("appId", appId);
        map.put("timeStamp", timeStamp);
        map.put("nonceStr", nonceStr);
        map.put("package", pkg);
        map.put("signType", "RSA");
        map.put("paySign", paySign);
        map.put("prepayId", prepayId);
        map.put("tradeType", "JSAPI");
        return Map.copyOf(map);
    }

    private static final long MAX_TIMESTAMP_SKEW_SECONDS = 300L;

    public static boolean verifySignature(Map<String, String> headers, String rawBody, WechatPayConfig config) {
        return verifySignature(headers, rawBody, config, Instant.now());
    }

    static boolean verifySignature(Map<String, String> headers, String rawBody, WechatPayConfig config, Instant now) {
        String timestamp = headerIgnoreCase(headers, HEADER_TIMESTAMP);
        String nonce = headerIgnoreCase(headers, HEADER_NONCE);
        String signatureBase64 = headerIgnoreCase(headers, HEADER_SIGNATURE);
        String serial = headerIgnoreCase(headers, HEADER_SERIAL);
        if (timestamp == null || nonce == null || signatureBase64 == null || serial == null) {
            return false;
        }
        String trimmedTs = timestamp.strip();
        long epochSeconds;
        try {
            epochSeconds = Long.parseLong(trimmedTs);
        } catch (NumberFormatException e) {
            return false;
        }
        long skew = Math.abs((now == null ? Instant.now() : now).getEpochSecond() - epochSeconds);
        if (skew > MAX_TIMESTAMP_SKEW_SECONDS) {
            return false;
        }
        PublicKey verifyKey = resolveVerificationKey(serial.strip(), config);
        if (verifyKey == null) {
            return false;
        }
        String message = trimmedTs + "\n" + nonce.strip() + "\n" + (rawBody == null ? "" : rawBody) + "\n";
        return verifySha256WithRsa(message, signatureBase64.strip(), verifyKey);
    }

    /**
     * Resolves verification key with PUB_KEY_ID_ priority, falling back to platform certificate serial lookup
     * for smooth dual-track certificate/public-key rotation.
     */
    public static PublicKey resolveVerificationKey(String serialHeader, WechatPayConfig config) {
        if (serialHeader == null || serialHeader.isBlank() || config == null) {
            return null;
        }
        String normalized = serialHeader.strip();
        if (config.hasPublicKey() && normalized.equals(config.publicKeyId())) {
            return config.wechatPublicKey();
        }
        PublicKey certKey = config.platformCertificates().get(normalized.toUpperCase(Locale.ROOT));
        if (certKey != null) {
            return certKey;
        }
        return config.platformCertificates().get(normalized);
    }

    public static String decryptAesGcm(byte[] apiV3Key, String associatedData, String nonce, String ciphertextBase64) {
        if (apiV3Key == null || apiV3Key.length != 32) {
            throw new IllegalArgumentException("apiV3Key must be 32 bytes");
        }
        if (nonce == null || ciphertextBase64 == null) {
            throw new IllegalArgumentException("nonce and ciphertext are required");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            SecretKeySpec keySpec = new SecretKeySpec(apiV3Key, "AES");
            GCMParameterSpec gcmSpec = new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8));
            cipher.init(Cipher.DECRYPT_MODE, keySpec, gcmSpec);
            if (associatedData != null && !associatedData.isEmpty()) {
                cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            }
            byte[] plain = cipher.doFinal(Base64.getDecoder().decode(ciphertextBase64));
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new IllegalStateException("AEAD_AES_256_GCM decryption failed", ex);
        }
    }

    public static String encryptAesGcm(byte[] apiV3Key, String associatedData, String nonce, String plaintext) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            SecretKeySpec keySpec = new SecretKeySpec(apiV3Key, "AES");
            GCMParameterSpec gcmSpec = new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8));
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, gcmSpec);
            if (associatedData != null && !associatedData.isEmpty()) {
                cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            }
            byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(sealed);
        } catch (Exception ex) {
            throw new IllegalStateException("AEAD_AES_256_GCM encryption failed", ex);
        }
    }

    public static String signSha256WithRsa(String message, PrivateKey privateKey) {
        try {
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initSign(privateKey);
            sig.update(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(sig.sign());
        } catch (Exception ex) {
            throw new IllegalStateException("RSA-SHA256 signing failed", ex);
        }
    }

    public static boolean verifySha256WithRsa(String message, String signatureBase64, PublicKey publicKey) {
        try {
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initVerify(publicKey);
            sig.update(message.getBytes(StandardCharsets.UTF_8));
            return sig.verify(Base64.getDecoder().decode(signatureBase64));
        } catch (Exception ex) {
            return false;
        }
    }

    public static String headerIgnoreCase(Map<String, String> headers, String target) {
        if (headers == null || target == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (target.equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    public static String randomNonce(int len) {
        var sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(NONCE_ALPHABET.charAt(RANDOM.nextInt(NONCE_ALPHABET.length())));
        }
        return sb.toString();
    }
}
