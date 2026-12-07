package io.ledgermall.core.service;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.vertx.core.buffer.Buffer;
import java.util.Locale;
import java.util.Set;

/**
 * Strict Magic-Bytes and size-limit validator for uploaded image assets.
 */
public final class MediaMagicValidator {
    public static final long DEFAULT_MAX_SIZE_BYTES = 5L * 1024L * 1024L;
    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "image/jpeg", "image/png", "image/gif", "image/webp", "application/pdf");

    public record DetectedImage(String contentType, String extension) {}

    private MediaMagicValidator() {}

    public static void validatePresignMetadata(String fileName, String contentType, long sizeBytes, long maxSizeBytes) {
        if (fileName == null || fileName.isBlank()) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "fileName", "fileName is required");
        }
        String normalizedCt = normalizeContentType(contentType);
        if (!ALLOWED_CONTENT_TYPES.contains(normalizedCt)) {
            throw new MallException(MallErrorCode.MEDIA_TYPE_UNSUPPORTED, "contentType",
                    "Unsupported image contentType: " + contentType);
        }
        if (sizeBytes <= 0L) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "sizeBytes", "File size must be positive");
        }
        long effectiveMax = maxSizeBytes > 0L ? maxSizeBytes : DEFAULT_MAX_SIZE_BYTES;
        if (sizeBytes > effectiveMax) {
            throw new MallException(MallErrorCode.MEDIA_SIZE_EXCEEDED, "sizeBytes",
                    "File size exceeds limit of " + effectiveMax + " bytes");
        }
    }

    public static DetectedImage validateBytes(Buffer data, String declaredContentType, long maxSizeBytes) {
        if (data == null || data.length() == 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "file", "Uploaded file is empty");
        }
        long effectiveMax = maxSizeBytes > 0L ? maxSizeBytes : DEFAULT_MAX_SIZE_BYTES;
        if (data.length() > effectiveMax) {
            throw new MallException(MallErrorCode.MEDIA_SIZE_EXCEEDED, "file",
                    "File size exceeds limit of " + effectiveMax + " bytes");
        }
        DetectedImage detected = detectByMagicBytes(data);
        if (detected == null) {
            throw new MallException(MallErrorCode.MEDIA_TYPE_UNSUPPORTED, "file",
                    "File header magic bytes do not match a valid JPEG, PNG, GIF, WebP image, or PDF document");
        }
        if (declaredContentType != null && !declaredContentType.isBlank()) {
            String normalized = normalizeContentType(declaredContentType);
            if (!"application/octet-stream".equals(normalized) && !detected.contentType().equals(normalized)) {
                throw new MallException(MallErrorCode.MEDIA_TYPE_UNSUPPORTED, "contentType",
                        "Declared contentType " + normalized + " does not match file magic bytes "
                                + detected.contentType());
            }
        }
        return detected;
    }

    public static DetectedImage detectByMagicBytes(Buffer data) {
        if (data == null || data.length() < 4) {
            // PDF: %PDF-
        if (data.length() >= 5
                && data.getByte(0) == '%'
                && data.getByte(1) == 'P'
                && data.getByte(2) == 'D'
                && data.getByte(3) == 'F'
                && data.getByte(4) == '-') {
            return new DetectedImage("application/pdf", "pdf");
        }
        return null;
        }
        // JPEG: FF D8 FF
        if (data.getUnsignedByte(0) == 0xFF
                && data.getUnsignedByte(1) == 0xD8
                && data.getUnsignedByte(2) == 0xFF) {
            return new DetectedImage("image/jpeg", "jpg");
        }
        // PNG: 89 50 4E 47 0D 0A 1A 0A (and IHDR at offset 12 when >= 24 bytes)
        if (data.length() >= 8
                && data.getUnsignedByte(0) == 0x89
                && data.getUnsignedByte(1) == 0x50
                && data.getUnsignedByte(2) == 0x4E
                && data.getUnsignedByte(3) == 0x47
                && data.getUnsignedByte(4) == 0x0D
                && data.getUnsignedByte(5) == 0x0A
                && data.getUnsignedByte(6) == 0x1A
                && data.getUnsignedByte(7) == 0x0A) {
            if (data.length() >= 16 && data.getInt(12) != 0x49484452) {
                // PDF: %PDF-
        if (data.length() >= 5
                && data.getByte(0) == '%'
                && data.getByte(1) == 'P'
                && data.getByte(2) == 'D'
                && data.getByte(3) == 'F'
                && data.getByte(4) == '-') {
            return new DetectedImage("application/pdf", "pdf");
        }
        return null;
            }
            return new DetectedImage("image/png", "png");
        }
        // GIF: GIF87a or GIF89a
        if (data.length() >= 6
                && data.getByte(0) == 'G'
                && data.getByte(1) == 'I'
                && data.getByte(2) == 'F'
                && data.getByte(3) == '8'
                && (data.getByte(4) == '7' || data.getByte(4) == '9')
                && data.getByte(5) == 'a') {
            return new DetectedImage("image/gif", "gif");
        }
        // WebP: RIFF....WEBP
        if (data.length() >= 12
                && data.getByte(0) == 'R'
                && data.getByte(1) == 'I'
                && data.getByte(2) == 'F'
                && data.getByte(3) == 'F'
                && data.getByte(8) == 'W'
                && data.getByte(9) == 'E'
                && data.getByte(10) == 'B'
                && data.getByte(11) == 'P') {
            return new DetectedImage("image/webp", "webp");
        }
        // PDF: %PDF-
        if (data.length() >= 5
                && data.getByte(0) == '%'
                && data.getByte(1) == 'P'
                && data.getByte(2) == 'D'
                && data.getByte(3) == 'F'
                && data.getByte(4) == '-') {
            return new DetectedImage("application/pdf", "pdf");
        }
        return null;
    }

    public static String normalizeContentType(String contentType) {
        if (contentType == null) {
            return "";
        }
        String base = contentType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        if ("image/jpg".equals(base)) {
            return "image/jpeg";
        }
        return base;
    }
}
