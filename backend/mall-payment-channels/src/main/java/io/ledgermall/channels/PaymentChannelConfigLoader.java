package io.ledgermall.channels;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.X509Certificate;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Loads WeChat Pay V3 and Alipay RSA2 credentials strictly from runtime settings / env / read-only PEM files.
 * Database persistence of private keys is strictly prohibited.
 */
public final class PaymentChannelConfigLoader {
    private PaymentChannelConfigLoader() {}

    public static WechatPayConfig loadWechatConfig(Function<String, String> lookup) {
        Objects.requireNonNull(lookup, "lookup");
        String mchId = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_MCH_ID"));
        String appId = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_APP_ID"));
        String mchSerialNo = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_MCH_SERIAL_NO"));
        String apiV3Key = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_API_V3_KEY"));
        String privateKeyPem = resolvePem(
                lookup.apply("APP_MODULE_MALL_WECHAT_MCH_PRIVATE_KEY_PATH"),
                lookup.apply("APP_MODULE_MALL_WECHAT_MCH_PRIVATE_KEY_PEM"));

        String publicKeyId = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_PUBLIC_KEY_ID"));
        String publicKeyPem = resolvePem(
                lookup.apply("APP_MODULE_MALL_WECHAT_PUBLIC_KEY_PATH"),
                lookup.apply("APP_MODULE_MALL_WECHAT_PUBLIC_KEY_PEM"));

        Map<String, PublicKey> platformCerts = loadPlatformCertificates(lookup);

        String notifyUrl = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_NOTIFY_URL"));
        String refundNotifyUrl = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_REFUND_NOTIFY_URL"));
        String transferNotifyUrl = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_TRANSFER_NOTIFY_URL"));
        String transferSceneId = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_TRANSFER_SCENE_ID"));
        String baseUrl = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_BASE_URL"));
        if (baseUrl == null) {
            baseUrl = "https://api.mch.weixin.qq.com";
        }
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }

        PrivateKey privateKey = privateKeyPem == null ? null : PemKeyLoader.loadPrivateKeyFromPem(privateKeyPem);
        PublicKey wechatPublicKey = publicKeyPem == null ? null : PemKeyLoader.loadPublicKeyFromPem(publicKeyPem);
        byte[] apiV3Bytes = apiV3Key == null ? null : apiV3Key.getBytes(StandardCharsets.UTF_8);
        if (apiV3Bytes != null && apiV3Bytes.length != 32) {
            throw new IllegalArgumentException("APP_MODULE_MALL_WECHAT_API_V3_KEY must be exactly 32 UTF-8 bytes");
        }

        return new WechatPayConfig(
                mchId, appId, mchSerialNo, privateKey, apiV3Bytes,
                publicKeyId, wechatPublicKey, platformCerts,
                notifyUrl, refundNotifyUrl, transferNotifyUrl,
                transferSceneId == null ? "1005" : transferSceneId,
                baseUrl);
    }

    public static AlipayConfig loadAlipayConfig(Function<String, String> lookup) {
        Objects.requireNonNull(lookup, "lookup");
        String appId = trimOrNull(lookup.apply("APP_MODULE_MALL_ALIPAY_APP_ID"));
        String privateKeyPem = resolvePem(
                lookup.apply("APP_MODULE_MALL_ALIPAY_PRIVATE_KEY_PATH"),
                lookup.apply("APP_MODULE_MALL_ALIPAY_PRIVATE_KEY_PEM"));
        String publicKeyPem = resolvePem(
                lookup.apply("APP_MODULE_MALL_ALIPAY_PUBLIC_KEY_PATH"),
                lookup.apply("APP_MODULE_MALL_ALIPAY_PUBLIC_KEY_PEM"));
        String notifyUrl = trimOrNull(lookup.apply("APP_MODULE_MALL_ALIPAY_NOTIFY_URL"));
        String returnUrl = trimOrNull(lookup.apply("APP_MODULE_MALL_ALIPAY_RETURN_URL"));
        String gatewayUrl = trimOrNull(lookup.apply("APP_MODULE_MALL_ALIPAY_GATEWAY_URL"));
        if (gatewayUrl == null) {
            gatewayUrl = "https://openapi.alipay.com/gateway.do";
        }
        PrivateKey privateKey = privateKeyPem == null ? null : PemKeyLoader.loadPrivateKeyFromPem(privateKeyPem);
        PublicKey alipayPublicKey = publicKeyPem == null ? null : PemKeyLoader.loadPublicKeyFromPem(publicKeyPem);
        return new AlipayConfig(appId, privateKey, alipayPublicKey, notifyUrl, returnUrl, gatewayUrl);
    }

    private static Map<String, PublicKey> loadPlatformCertificates(Function<String, String> lookup) {
        var certs = new LinkedHashMap<String, PublicKey>();
        String singleSerial = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_PLATFORM_CERT_SERIAL"));
        String singlePem = resolvePem(
                lookup.apply("APP_MODULE_MALL_WECHAT_PLATFORM_CERT_PATH"),
                lookup.apply("APP_MODULE_MALL_WECHAT_PLATFORM_CERT_PEM"));
        if (singlePem != null) {
            if (singlePem.contains("BEGIN CERTIFICATE")) {
                X509Certificate cert = PemKeyLoader.loadCertificateFromPem(singlePem);
                String serial = singleSerial != null ? singleSerial.toUpperCase(Locale.ROOT)
                        : PemKeyLoader.certificateSerialHex(cert);
                certs.put(serial, cert.getPublicKey());
            } else if (singleSerial != null) {
                certs.put(singleSerial.toUpperCase(Locale.ROOT), PemKeyLoader.loadPublicKeyFromPem(singlePem));
            }
        }
        String certsDir = trimOrNull(lookup.apply("APP_MODULE_MALL_WECHAT_PLATFORM_CERTS_DIR"));
        if (certsDir != null) {
            Path dir = Path.of(certsDir);
            if (Files.isDirectory(dir)) {
                try (Stream<Path> files = Files.list(dir)) {
                    files.filter(Files::isRegularFile)
                            .filter(p -> p.getFileName().toString().endsWith(".pem")
                                    || p.getFileName().toString().endsWith(".crt"))
                            .forEach(p -> {
                                String pem = PemKeyLoader.readFileUtf8(p.toString());
                                if (pem.contains("BEGIN CERTIFICATE")) {
                                    X509Certificate cert = PemKeyLoader.loadCertificateFromPem(pem);
                                    certs.put(PemKeyLoader.certificateSerialHex(cert), cert.getPublicKey());
                                }
                            });
                } catch (Exception ex) {
                    throw new IllegalStateException("Failed to scan WeChat platform certs dir: " + certsDir, ex);
                }
            }
        }
        return Map.copyOf(certs);
    }

    private static String resolvePem(String pathRaw, String inlineRaw) {
        String path = trimOrNull(pathRaw);
        if (path != null) {
            return PemKeyLoader.readFileUtf8(path);
        }
        return trimOrNull(inlineRaw);
    }

    private static String trimOrNull(String val) {
        if (val == null) {
            return null;
        }
        String trimmed = val.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public record WechatPayConfig(
            String mchId,
            String appId,
            String mchSerialNo,
            PrivateKey merchantPrivateKey,
            byte[] apiV3Key,
            String publicKeyId,
            PublicKey wechatPublicKey,
            Map<String, PublicKey> platformCertificates,
            String notifyUrl,
            String refundNotifyUrl,
            String transferNotifyUrl,
            String transferSceneId,
            String baseUrl) {
        public WechatPayConfig {
            platformCertificates = platformCertificates == null ? Map.of() : Map.copyOf(platformCertificates);
        }

        public boolean hasPublicKey() {
            return publicKeyId != null && !publicKeyId.isBlank() && wechatPublicKey != null;
        }

        public boolean hasPlatformCerts() {
            return !platformCertificates.isEmpty();
        }

        public boolean isConfigured() {
            return mchId != null && appId != null && mchSerialNo != null
                    && merchantPrivateKey != null && apiV3Key != null && apiV3Key.length == 32
                    && (hasPublicKey() || hasPlatformCerts());
        }

        public String credentialMode() {
            if (!isConfigured()) {
                return "UNCONFIGURED";
            }
            if (hasPublicKey() && hasPlatformCerts()) {
                return "PUB_KEY_ID_AND_CERT_DUAL_TRACK";
            }
            if (hasPublicKey()) {
                return "PUB_KEY_ID_ONLY";
            }
            return "PLATFORM_CERT_ONLY";
        }
    }

    public record AlipayConfig(
            String appId,
            PrivateKey merchantPrivateKey,
            PublicKey alipayPublicKey,
            String notifyUrl,
            String returnUrl,
            String gatewayUrl) {
        public boolean isConfigured() {
            return appId != null && merchantPrivateKey != null && alipayPublicKey != null;
        }

        public String credentialMode() {
            return isConfigured() ? "RSA2_CONFIGURED" : "UNCONFIGURED";
        }
    }
}
