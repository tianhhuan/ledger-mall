package io.ledgermall.core.model;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * Deterministic canonical JSON serializer and SHA-256 spec-hash generator for SKU specifications.
 */
public final class SpecHash {
    private static final HexFormat HEX = HexFormat.of();

    private SpecHash() {}

    public static String sha256Hex(Map<String, ?> spec) {
        if (spec == null) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "spec", "spec is required");
        }
        String canonical = canonicalJson(spec);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HEX.formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    public static String canonicalJson(Map<String, ?> spec) {
        if (spec == null) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "spec", "spec is required");
        }
        var out = new StringBuilder(64);
        appendValue(out, spec);
        return out.toString();
    }

    private static void appendValue(StringBuilder out, Object value) {
        switch (value) {
            case null -> out.append("null");
            case Map<?, ?> map -> appendMap(out, map);
            case Collection<?> list -> appendList(out, list);
            case String str -> appendString(out, str);
            case Boolean bool -> out.append(bool ? "true" : "false");
            case BigDecimal bd -> out.append(bd.stripTrailingZeros().toPlainString());
            case Integer i -> out.append(i.intValue());
            case Long l -> out.append(l.longValue());
            case Number num -> out.append(new BigDecimal(num.toString()).stripTrailingZeros().toPlainString());
            default -> appendString(out, value.toString());
        }
    }

    private static void appendMap(StringBuilder out, Map<?, ?> map) {
        var sorted = new TreeMap<String, Object>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "spec", "spec map keys must not be null");
            }
            String key = entry.getKey().toString();
            if (sorted.containsKey(key)) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "spec", "Duplicate spec key: " + key);
            }
            sorted.put(key, entry.getValue());
        }
        out.append('{');
        boolean first = true;
        for (Map.Entry<String, Object> entry : sorted.entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            appendString(out, entry.getKey());
            out.append(':');
            appendValue(out, entry.getValue());
        }
        out.append('}');
    }

    private static void appendList(StringBuilder out, Collection<?> items) {
        out.append('[');
        boolean first = true;
        for (Object item : items) {
            if (!first) {
                out.append(',');
            }
            first = false;
            appendValue(out, item);
        }
        out.append(']');
    }

    private static void appendString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
