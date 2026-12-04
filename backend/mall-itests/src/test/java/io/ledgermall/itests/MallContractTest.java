package io.ledgermall.itests;

import io.adminplatform.http.Contract;
import io.adminplatform.testkit.openapi.OpenApiTool;
import io.vertx.core.json.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;
import static org.junit.jupiter.api.Assertions.*;

final class MallContractTest {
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

        Contract.Operation register = byId.get("mallRegisterMember");
        assertNotNull(register);
        assertTrue(register.extension());
        assertTrue(register.publicRoute());
        assertNull(register.securityScheme());

        Contract.Operation login = byId.get("mallLoginMember");
        assertNotNull(login);
        assertTrue(login.extension());
        assertTrue(login.publicRoute());

        Contract.Operation logout = byId.get("mallLogoutMember");
        assertNotNull(logout);
        assertTrue(logout.extension());
        assertFalse(logout.publicRoute());
        assertEquals("mallBearerAuth", logout.securityScheme());

        Contract.Operation me = byId.get("mallGetCurrentMember");
        assertNotNull(me);
        assertTrue(me.extension());
        assertFalse(me.publicRoute());
        assertEquals("mallBearerAuth", me.securityScheme());

        Contract.Operation listMembers = byId.get("mallListMembers");
        assertNotNull(listMembers);
        assertTrue(listMembers.extension());
        assertEquals("bearerAuth", listMembers.securityScheme());
        assertEquals("mall:member:read", listMembers.permission());

        Contract.Operation updateStatus = byId.get("mallUpdateMemberStatus");
        assertNotNull(updateStatus);
        assertTrue(updateStatus.extension());
        assertEquals("bearerAuth", updateStatus.securityScheme());
        assertEquals("mall:member:write", updateStatus.permission());

        Path mergedYamlOut = tempDir.resolve("merged-openapi.yaml");
        OpenApiTool.mergeYamlFromClasspath(mergedYamlOut, List.of(yamlPath));
        Map<String, Object> mergedDoc = new Yaml().load(Files.readString(mergedYamlOut));
        Map<String, Object> paths = (Map<String, Object>) mergedDoc.get("paths");
        assertTrue(paths.containsKey("/api/v1/auth/login"));
        assertTrue(paths.containsKey("/api/v1/mall/auth/register"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/members/{id}/status"));

        String seedSql = Files.readString(root.resolve("db/migrations/modules/mall-core/V002__mall_admin_seed.sql"));
        Set<String> seededPerms = Pattern.compile("'(mall:[a-z0-9-]+:[a-z0-9-]+)'")
                .matcher(seedSql)
                .results()
                .map(m -> m.group(1))
                .collect(Collectors.toSet());
        assertEquals(Set.of("mall:member:read", "mall:member:write", "mall:merchant:read"), seededPerms);
        assertTrue(seededPerms.containsAll(Set.of("mall:member:read", "mall:member:write")));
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
