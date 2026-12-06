package io.ledgermall.channels;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure JDK 21 JCA RSA2 (SHA256withRSA) signing and rsaCheckV1 verification primitives for Alipay.
 */
public final class AlipayRsa2Crypto {
    private AlipayRsa2Crypto() {}

    public static String signParams(Map<String, String> params, PrivateKey privateKey) {
        String content = canonicalContent(params, false);
        return signSha256WithRsa(content, privateKey);
    }

    public static String signNotifyParams(Map<String, String> params, PrivateKey privateKey) {
        String content = canonicalContent(params, true);
        return signSha256WithRsa(content, privateKey);
    }

    /**
     * Verifies outbound Alipay gateway API request signature (which includes {@code sign_type}).
     */
    public static boolean verifyRequestSignature(Map<String, String> params, PublicKey publicKey) {
        if (params == null || publicKey == null) {
            return false;
        }
        String sign = params.get("sign");
        if (sign == null || sign.isBlank()) {
            return false;
        }
        return verifySha256WithRsa(canonicalContent(params, false), sign.strip(), publicKey);
    }

    /**
     * Strict Alipay rsaCheckV1: excludes BOTH sign and sign_type before sorting and verifying RSA2 signature.
     */
    public static boolean rsaCheckV1(Map<String, String> params, PublicKey alipayPublicKey) {
        if (params == null || alipayPublicKey == null) {
            return false;
        }
        String sign = params.get("sign");
        String signType = params.get("sign_type");
        if (sign == null || sign.isBlank()) {
            return false;
        }
        if (signType != null && !signType.isBlank() && !"RSA2".equalsIgnoreCase(signType.strip())) {
            return false;
        }
        return verifySha256WithRsa(canonicalContent(params, true), sign.strip(), alipayPublicKey);
    }

    private static String canonicalContent(Map<String, String> params, boolean excludeSignType) {
        var sorted = new TreeMap<String, String>();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            String key = entry.getKey();
            String val = entry.getValue();
            if (key != null && !key.isBlank()
                    && !"sign".equals(key)
                    && (!excludeSignType || !"sign_type".equals(key))
                    && val != null && !val.isEmpty()) {
                sorted.put(key, val);
            }
        }
        return joinCanonical(sorted);
    }

    public static boolean verifyResponseJsonNodeSignature(String rawNodeJson, String signBase64,
                                                         PublicKey alipayPublicKey) {
        if (rawNodeJson == null || signBase64 == null || signBase64.isBlank() || alipayPublicKey == null) {
            return false;
        }
        return verifySha256WithRsa(rawNodeJson, signBase64.strip(), alipayPublicKey);
    }

    public static Map<String, String> parseFormUrlEncoded(String rawBody) {
        var map = new LinkedHashMap<String, String>();
        if (rawBody == null || rawBody.isBlank()) {
            return map;
        }
        String[] pairs = rawBody.split("&");
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                continue;
            }
            int idx = pair.indexOf('=');
            String key = idx >= 0 ? pair.substring(0, idx) : pair;
            String val = idx >= 0 ? pair.substring(idx + 1) : "";
            String decodedKey = URLDecoder.decode(key, StandardCharsets.UTF_8);
            String decodedVal = URLDecoder.decode(val, StandardCharsets.UTF_8);
            map.put(decodedKey, decodedVal);
        }
        return map;
    }

    public static String encodeFormUrlEncoded(Map<String, String> params) {
        var sb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (entry.getValue() == null) {
                continue;
            }
            if (!first) {
                sb.append('&');
            }
            first = false;
            sb.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8));
            sb.append('=');
            sb.append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    public static String buildRedirectUrl(String gatewayUrl, Map<String, String> signedParams) {
        String sep = gatewayUrl.contains("?") ? "&" : "?";
        return gatewayUrl + sep + encodeFormUrlEncoded(signedParams);
    }

    public static String buildAutoSubmitFormHtml(String gatewayUrl, Map<String, String> signedParams) {
        var sb = new StringBuilder();
        sb.append("<form id=\"alipayForm\" name=\"alipayForm\" action=\"")
                .append(escapeHtmlAttr(gatewayUrl))
                .append("\" method=\"POST\">");
        for (Map.Entry<String, String> entry : signedParams.entrySet()) {
            if (entry.getValue() != null) {
                sb.append("<input type=\"hidden\" name=\"")
                        .append(escapeHtmlAttr(entry.getKey()))
                        .append("\" value=\"")
                        .append(escapeHtmlAttr(entry.getValue()))
                        .append("\"/>");
            }
        }
        sb.append("<input type=\"submit\" value=\"Pay\"/></form>");
        return sb.toString();
    }

    public static String centsToYuanString(long cents) {
        return BigDecimal.valueOf(cents, 2).setScale(2, RoundingMode.UNNECESSARY).toPlainString();
    }

    public static long yuanStringToCents(String yuanStr) {
        if (yuanStr == null || yuanStr.isBlank()) {
            return 0L;
        }
        BigDecimal bd = new BigDecimal(yuanStr.strip()).movePointRight(2);
        return bd.setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    public static String signSha256WithRsa(String content, PrivateKey privateKey) {
        try {
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initSign(privateKey);
            sig.update(content.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(sig.sign());
        } catch (Exception ex) {
            throw new IllegalStateException("Alipay RSA2 signing failed", ex);
        }
    }

    public static boolean verifySha256WithRsa(String content, String signBase64, PublicKey publicKey) {
        try {
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initVerify(publicKey);
            sig.update(content.getBytes(StandardCharsets.UTF_8));
            return sig.verify(Base64.getDecoder().decode(signBase64));
        } catch (Exception ex) {
            return false;
        }
    }

    private static String joinCanonical(TreeMap<String, String> sorted) {
        var sb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            if (!first) {
                sb.append('&');
            }
            first = false;
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return sb.toString();
    }

    private static String escapeHtmlAttr(String s) {
        return s.replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }
}
