package io.ledgermall.core;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.internal.DefaultLogisticsService;
import io.ledgermall.core.internal.DefaultRegionService;
import io.ledgermall.core.internal.RegionRepository.RegionRow;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.ShippingChargeType;
import io.ledgermall.core.model.ShippingTemplate;
import io.ledgermall.core.model.ShippingTemplateDetail;
import io.ledgermall.core.model.ShippingTemplateRule;
import io.ledgermall.core.model.ShippingTemplateStatus;
import io.ledgermall.core.service.MediaMagicValidator;
import io.ledgermall.core.service.ShippingFeeCalculator;
import io.ledgermall.core.service.ShippingFeeCalculator.ShippingLine;
import io.vertx.core.buffer.Buffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class MallSliceS1BUnitTest {

    @Test
    void mediaMagicValidatorDetectsFormatsAndRejectsSpoofedOrOversizedPayload() {
        byte[] pngHeader = new byte[]{
                (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
                0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
                0x00, 0x00, 0x00, 0x01
        };
        var png = MediaMagicValidator.validateBytes(Buffer.buffer(pngHeader), "image/png", 1024);
        assertEquals("image/png", png.contentType());
        assertEquals("png", png.extension());

        byte[] jpgHeader = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10};
        var jpg = MediaMagicValidator.validateBytes(Buffer.buffer(jpgHeader), "image/jpeg", 1024);
        assertEquals("image/jpeg", jpg.contentType());
        assertEquals("jpg", jpg.extension());

        byte[] gifHeader = "GIF89a\u0001\u0000\u0001\u0000".getBytes(StandardCharsets.US_ASCII);
        var gif = MediaMagicValidator.validateBytes(Buffer.buffer(gifHeader), "image/gif", 1024);
        assertEquals("image/gif", gif.contentType());

        byte[] webpHeader = new byte[]{'R', 'I', 'F', 'F', 0x10, 0, 0, 0, 'W', 'E', 'B', 'P', 'V', 'P', '8', ' '};
        var webp = MediaMagicValidator.validateBytes(Buffer.buffer(webpHeader), "image/webp", 1024);
        assertEquals("image/webp", webp.contentType());

        // Disguised HTML/EXE claiming to be image/png must be rejected with MEDIA_TYPE_UNSUPPORTED
        MallException spoofed = assertThrows(MallException.class, () ->
                MediaMagicValidator.validateBytes(
                        Buffer.buffer("<html><script>alert(1)</script></html>"), "image/png", 1024));
        assertEquals(MallErrorCode.MEDIA_TYPE_UNSUPPORTED, spoofed.code());

        // Mismatched declared Content-Type must be rejected
        MallException mismatch = assertThrows(MallException.class, () ->
                MediaMagicValidator.validateBytes(Buffer.buffer(pngHeader), "image/jpeg", 1024));
        assertEquals(MallErrorCode.MEDIA_TYPE_UNSUPPORTED, mismatch.code());

        // Oversized payload must be rejected with MEDIA_SIZE_EXCEEDED
        MallException oversized = assertThrows(MallException.class, () ->
                MediaMagicValidator.validateBytes(Buffer.buffer(pngHeader), "image/png", 10));
        assertEquals(MallErrorCode.MEDIA_SIZE_EXCEEDED, oversized.code());
    }

    @Test
    void logisticsExtractsSfPhoneTail4AndBuildsExactCacheKey() {
        assertEquals("5678", DefaultLogisticsService.extractPhoneTail4("shunfeng", "13812345678"));
        assertEquals("5678", DefaultLogisticsService.extractPhoneTail4("shunfengkuaiyun", "+86 138-1234-5678"));
        assertNull(DefaultLogisticsService.extractPhoneTail4("yuantong", "13812345678"));

        assertThrows(MallException.class, () -> DefaultLogisticsService.extractPhoneTail4("shunfeng", "123"));

        assertEquals(
                "s1b:logistics:shunfeng:SF10001:5678",
                DefaultLogisticsService.buildCacheKey("s1b:", "shunfeng", "SF10001", "5678"));
        assertEquals(
                "s1b:logistics:shunfengkuaiyun:SFK20002:4321",
                DefaultLogisticsService.buildCacheKey("s1b", "shunfengkuaiyun", "SFK20002", "4321"));
        assertEquals(
                "s1b:logistics:yuantong:YT90001:none",
                DefaultLogisticsService.buildCacheKey("s1b:", "yuantong", "YT90001", null));
    }

    @Test
    void regionTreeBuildsThreeLevelHierarchy() {
        var rows = List.of(
                new RegionRow(1L, 0L, 1, "110000000000", "北京市"),
                new RegionRow(2L, 1L, 2, "110100000000", "北京市"),
                new RegionRow(3L, 2L, 3, "110101000000", "东城区"));
        var tree = DefaultRegionService.buildTree(rows);
        assertEquals(3, tree.totalNodes());
        assertEquals(1, tree.items().size());
        assertEquals("北京市", tree.items().getFirst().name());
        assertEquals("东城区", tree.items().getFirst().children().getFirst().children().getFirst().name());
    }

    @Test
    void shippingFeeCalculatorMatchesCandidateRegionCodesWithDefaultFallback() {
        Instant now = Instant.now();
        var tpl = new ShippingTemplate(10L, "default", 1L, "TPL", "区域模板",
                ShippingChargeType.FLAT, 0L, ShippingTemplateStatus.ACTIVE, 1L, now, now);
        var defaultRule = new ShippingTemplateRule(1L, "default", 10L, "DEFAULT", 1L, 1000L, 1L, 500L, now, now);
        var provRule = new ShippingTemplateRule(2L, "default", 10L, "330000000000", 1L, 600L, 1L, 300L, now, now);
        var detail = new ShippingTemplateDetail(tpl, List.of(defaultRule, provRule));
        var lines = List.of(new ShippingLine(ItemType.PHYSICAL, 10L, 5000L, 1, 500));

        assertEquals(600L, ShippingFeeCalculator.calculateWithCandidates(
                lines, Map.of(10L, detail), List.of("330106000000", "330100000000", "330000000000")));
        assertEquals(1000L, ShippingFeeCalculator.calculateWithCandidates(
                lines, Map.of(10L, detail), List.of("110101000000", "110100000000", "110000000000")));
    }
}
