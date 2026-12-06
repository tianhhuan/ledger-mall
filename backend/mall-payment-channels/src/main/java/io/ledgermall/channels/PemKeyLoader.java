package io.ledgermall.channels;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Locale;

/**
 * Pure JDK 21 JCA PEM key and X.509 certificate loader (zero BouncyCastle dependency).
 */
public final class PemKeyLoader {
    private PemKeyLoader() {}

    public static String readFileUtf8(String path) {
        try {
            return Files.readString(Path.of(path.strip()), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read PEM file: " + path, ex);
        }
    }

    public static PrivateKey loadPrivateKeyFromPem(String pem) {
        if (pem == null || pem.isBlank()) {
            throw new IllegalArgumentException("Private key PEM must not be blank");
        }
        String normalized = normalizePem(pem);
        byte[] der = decodePemBlock(normalized, "PRIVATE KEY");
        try {
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid PKCS#8 RSA private key PEM", ex);
        }
    }

    public static PublicKey loadPublicKeyFromPem(String pem) {
        if (pem == null || pem.isBlank()) {
            throw new IllegalArgumentException("Public key PEM must not be blank");
        }
        String normalized = normalizePem(pem);
        if (normalized.contains("BEGIN CERTIFICATE")) {
            return loadCertificateFromPem(normalized).getPublicKey();
        }
        byte[] der = decodePemBlock(normalized, "PUBLIC KEY");
        try {
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid X.509 RSA public key PEM", ex);
        }
    }

    public static X509Certificate loadCertificateFromPem(String pem) {
        if (pem == null || pem.isBlank()) {
            throw new IllegalArgumentException("Certificate PEM must not be blank");
        }
        String normalized = normalizePem(pem);
        byte[] der = decodePemBlock(normalized, "CERTIFICATE");
        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            return (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(der));
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid X.509 certificate PEM", ex);
        }
    }

    public static String certificateSerialHex(X509Certificate cert) {
        return cert.getSerialNumber().toString(16).toUpperCase(Locale.ROOT);
    }

    private static String normalizePem(String raw) {
        return raw.replace("\\n", "\n").strip();
    }

    private static byte[] decodePemBlock(String pem, String expectedHeaderType) {
        String beginMarker = "-----BEGIN " + expectedHeaderType + "-----";
        String endMarker = "-----END " + expectedHeaderType + "-----";
        String body = pem;
        int beginIdx = pem.indexOf(beginMarker);
        int endIdx = pem.indexOf(endMarker);
        if (beginIdx >= 0 && endIdx > beginIdx) {
            body = pem.substring(beginIdx + beginMarker.length(), endIdx);
        }
        String compact = body.replaceAll("\\s+", "");
        if (compact.isEmpty()) {
            throw new IllegalArgumentException("Empty PEM block for " + expectedHeaderType);
        }
        return Base64.getDecoder().decode(compact);
    }
}
