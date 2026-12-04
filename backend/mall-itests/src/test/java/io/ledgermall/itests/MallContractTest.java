package io.ledgermall.itests;

import io.adminplatform.http.Contract;
import io.adminplatform.testkit.openapi.OpenApiTool;
import io.vertx.core.json.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;
import static org.junit.jupiter.api.Assertions.*;

final class MallContractTest {
    private static final Set<String> EXPECTED_OPERATIONS = Set.of(
            "mallRegisterMember",
            "mallLoginMember",
            "mallLogoutMember",
            "mallGetCurrentMember",
            "mallListMembers",
            "mallUpdateMemberStatus",
            "mallListStoreCategories",
            "mallListStoreSpus",
            "mallGetStoreSpuDetail",
            "mallAdminListCategories",
            "mallAdminCreateCategory",
            "mallAdminUpdateCategory",
            "mallAdminListSpus",
            "mallAdminCreateSpu",
            "mallAdminGetSpu",
            "mallAdminUpdateSpu",
            "mallAdminAddSku",
            "mallAdminPublishSpu",
            "mallAdminAuditSpu",
            "mallAdminChangeSpuSaleStatus",
            "mallAdminGetInventory",
            "mallAdminAdjustInventory",
            "mallAdminListInventoryLogs",
            // Slice 1.3 (17 endpoints)
            "mallGetCart",
            "mallUpsertCartItem",
            "mallRemoveCartItem",
            "mallAdminCreateCouponTemplate",
            "mallAdminListCouponTemplates",
            "mallClaimCoupon",
            "mallListMyCoupons",
            "mallPreviewOrder",
            "mallPlaceOrder",
            "mallListMyOrders",
            "mallGetMyOrder",
            "mallCancelPayOrder",
            "mallConfirmBalancePayment",
            "mallCompleteOrder",
            "mallPaymentCallback",
            "mallAdminListOrders",
            "mallAdminGetOrder");

    @Test
    @SuppressWarnings("unchecked")
    void mallYamlMatchesBundledJsonMergesWithBaseAndAlignsPermissions(@TempDir Path tempDir) throws Exception {
        Path root = repoRoot();
        Path yamlPath = root.resolve("contracts/mall-core.yaml");
        Path bundledJsonPath = root.resolve("backend/mall-extension/src/main/resources/META-INF/contracts/mall-core.json");
        assertTrue(Files.isRegularFile(yamlPath));
        assertTrue(Files.isRegularFile(bundledJsonPath));

        Map<String, Object> parsedYaml = new Yaml().load(Files.readString(yamlPath));
        String regeneratedJson = OpenApiTool.toContractJson(parsedYaml);
        assertEquals(new JsonObject(Files.readString(bundledJsonPath)), new JsonObject(regeneratedJson),
                "mall-core.json has drifted from contracts/mall-core.yaml; re-run scripts/mall-openapi.sh");

        Contract merged = Contract.load(List.of("META-INF/contracts/mall-core.json"));
        Map<String, Contract.Operation> byId = merged.operations().stream()
                .collect(Collectors.toMap(Contract.Operation::id, op -> op));

        assertTrue(byId.containsKey("liveness"));
        assertTrue(byId.containsKey("listSystemModules"));

        List<Contract.Operation> mallOps = merged.operations().stream()
                .filter(op -> op.extension() && op.path().startsWith("/api/v1/mall/"))
                .toList();
        assertEquals(40, mallOps.size());
        assertEquals(EXPECTED_OPERATIONS, mallOps.stream().map(Contract.Operation::id).collect(Collectors.toSet()));

        // Slice 1.1 auth & member routes
        assertPublic(byId.get("mallRegisterMember"));
        assertPublic(byId.get("mallLoginMember"));
        assertSecured(byId.get("mallLogoutMember"), "mallBearerAuth", null);
        assertSecured(byId.get("mallGetCurrentMember"), "mallBearerAuth", null);
        assertSecured(byId.get("mallListMembers"), "bearerAuth", "mall:member:read");
        assertSecured(byId.get("mallUpdateMemberStatus"), "bearerAuth", "mall:member:write");

        // Slice 1.2 C-end public catalog routes
        assertPublic(byId.get("mallListStoreCategories"));
        assertPublic(byId.get("mallListStoreSpus"));
        assertPublic(byId.get("mallGetStoreSpuDetail"));

        // Slice 1.2 B-end category, product governance, and inventory routes
        assertSecured(byId.get("mallAdminListCategories"), "bearerAuth", "mall:category:read");
        assertSecured(byId.get("mallAdminCreateCategory"), "bearerAuth", "mall:category:write");
        assertSecured(byId.get("mallAdminUpdateCategory"), "bearerAuth", "mall:category:write");
        assertSecured(byId.get("mallAdminListSpus"), "bearerAuth", "mall:product:read");
        assertSecured(byId.get("mallAdminCreateSpu"), "bearerAuth", "mall:product:write");
        assertSecured(byId.get("mallAdminGetSpu"), "bearerAuth", "mall:product:read");
        assertSecured(byId.get("mallAdminUpdateSpu"), "bearerAuth", "mall:product:write");
        assertSecured(byId.get("mallAdminAddSku"), "bearerAuth", "mall:product:write");
        assertSecured(byId.get("mallAdminPublishSpu"), "bearerAuth", "mall:product:write");
        assertSecured(byId.get("mallAdminAuditSpu"), "bearerAuth", "mall:product:audit");
        assertSecured(byId.get("mallAdminChangeSpuSaleStatus"), "bearerAuth", "mall:product:write");
        assertSecured(byId.get("mallAdminGetInventory"), "bearerAuth", "mall:inventory:read");
        assertSecured(byId.get("mallAdminAdjustInventory"), "bearerAuth", "mall:inventory:write");
        assertSecured(byId.get("mallAdminListInventoryLogs"), "bearerAuth", "mall:inventory:read");

        // Slice 1.3 cart, coupons, orders & payments routes
        assertSecured(byId.get("mallGetCart"), "mallBearerAuth", null);
        assertSecured(byId.get("mallUpsertCartItem"), "mallBearerAuth", null);
        assertSecured(byId.get("mallRemoveCartItem"), "mallBearerAuth", null);
        assertSecured(byId.get("mallAdminCreateCouponTemplate"), "bearerAuth", "mall:coupon:write");
        assertSecured(byId.get("mallAdminListCouponTemplates"), "bearerAuth", "mall:coupon:read");
        assertSecured(byId.get("mallClaimCoupon"), "mallBearerAuth", null);
        assertSecured(byId.get("mallListMyCoupons"), "mallBearerAuth", null);
        assertSecured(byId.get("mallPreviewOrder"), "mallBearerAuth", null);
        assertSecured(byId.get("mallPlaceOrder"), "mallBearerAuth", null);
        assertSecured(byId.get("mallListMyOrders"), "mallBearerAuth", null);
        assertSecured(byId.get("mallGetMyOrder"), "mallBearerAuth", null);
        assertSecured(byId.get("mallCancelPayOrder"), "mallBearerAuth", null);
        assertSecured(byId.get("mallConfirmBalancePayment"), "mallBearerAuth", null);
        assertSecured(byId.get("mallCompleteOrder"), "mallBearerAuth", null);
        assertPublic(byId.get("mallPaymentCallback"));
        assertSecured(byId.get("mallAdminListOrders"), "bearerAuth", "mall:order:read");
        assertSecured(byId.get("mallAdminGetOrder"), "bearerAuth", "mall:order:read");

        Path mergedYamlOut = tempDir.resolve("merged-openapi.yaml");
        OpenApiTool.mergeYamlFromClasspath(mergedYamlOut, List.of(yamlPath));
        Map<String, Object> mergedDoc = new Yaml().load(Files.readString(mergedYamlOut));
        Map<String, Object> paths = (Map<String, Object>) mergedDoc.get("paths");
        assertTrue(paths.containsKey("/api/v1/auth/login"));
        assertTrue(paths.containsKey("/api/v1/mall/categories"));
        assertTrue(paths.containsKey("/api/v1/mall/spus/{id}"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/spus/{id}/audit"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/inventory/{skuId}/adjust"));
        assertTrue(paths.containsKey("/api/v1/mall/cart"));
        assertTrue(paths.containsKey("/api/v1/mall/orders"));
        assertTrue(paths.containsKey("/api/v1/mall/payments/callback/{channel}"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/orders/{orderNo}"));

        String seedV002 = Files.readString(root.resolve("db/migrations/modules/mall-core/V002__mall_admin_seed.sql"));
        String seedV004 = Files.readString(root.resolve("db/migrations/modules/mall-core/V004__mall_catalog_admin_seed.sql"));
        String seedV006 = Files.readString(root.resolve("db/migrations/modules/mall-core/V006__mall_trade_admin_seed.sql"));
        Set<String> seededPerms = Pattern.compile("'(mall:[a-z0-9-]+:[a-z0-9-]+)'")
                .matcher(seedV002 + "\n" + seedV004 + "\n" + seedV006)
                .results()
                .map(m -> m.group(1))
                .collect(Collectors.toSet());
        Set<String> expectedPerms = Set.of(
                "mall:member:read",
                "mall:member:write",
                "mall:merchant:read",
                "mall:category:read",
                "mall:category:write",
                "mall:product:read",
                "mall:product:write",
                "mall:product:audit",
                "mall:inventory:read",
                "mall:inventory:write",
                "mall:coupon:read",
                "mall:coupon:write",
                "mall:order:read",
                "mall:order:write");
        assertEquals(expectedPerms, seededPerms);

        Set<String> contractPerms = mallOps.stream()
                .map(Contract.Operation::permission)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        assertTrue(seededPerms.containsAll(contractPerms),
                "Missing permissions in V002+V004+V006 seed: " + contractPerms);
    }

    private static void assertPublic(Contract.Operation op) {
        assertNotNull(op);
        assertTrue(op.extension());
        assertTrue(op.publicRoute());
        assertNull(op.securityScheme());
        assertNull(op.permission());
    }

    private static void assertSecured(Contract.Operation op, String scheme, String permission) {
        assertNotNull(op);
        assertTrue(op.extension());
        assertFalse(op.publicRoute());
        assertEquals(scheme, op.securityScheme());
        assertEquals(permission, op.permission());
    }

    static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.isRegularFile(current.resolve("contracts/mall-core.yaml"))) {
            current = current.getParent();
        }
        if (current == null) {
            throw new IllegalStateException("Could not locate ledger-mall repository root");
        }
        return current;
    }
}
