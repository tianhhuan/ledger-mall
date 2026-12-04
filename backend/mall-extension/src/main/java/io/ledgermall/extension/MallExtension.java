package io.ledgermall.extension;

import io.adminplatform.api.AdminExtension;
import io.adminplatform.api.ExtensionContext;
import io.adminplatform.api.ModuleDescriptor;
import io.adminplatform.api.OutboxPublishRequest;
import io.adminplatform.infra.BizIdGenerator;
import io.adminplatform.persistence.OutboxRepository;
import io.ledgermall.core.service.MemberService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.OrderSplitStrategy;
import io.ledgermall.core.spi.PasswordHasher;
import io.ledgermall.core.spi.PromoAllocationStrategy;
import io.ledgermall.core.spi.SettlementStrategy;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import io.vertx.redis.client.Redis;
import io.vertx.sqlclient.Pool;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.mindrot.jbcrypt.BCrypt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * LedgerGate extension bridging mall-core domain services and SPIs to HTTP, security, and outbox infrastructure.
 */
public final class MallExtension implements AdminExtension {
    private static final Logger LOG = LoggerFactory.getLogger(MallExtension.class);
    private static final String MALL_JWT_SECRET_KEY = "APP_MODULE_MALL_JWT_SECRET";
    private static final String BASE_JWT_SECRET_KEY = "APP_JWT_SECRET";
    private static final String REDIS_PREFIX_KEY = "REDIS_KEY_PREFIX";
    private static final String BCRYPT_COST_KEY = "APP_MODULE_MALL_BCRYPT_COST";
    private static final String JWT_TTL_SECONDS_KEY = "APP_MODULE_MALL_JWT_TTL_SECONDS";

    private MallHttpHandlers httpHandlers;

    @Override
    public ModuleDescriptor descriptor() {
        return new ModuleDescriptor("mall", "LedgerMall Core", "0.1.0",
                "Multi-channel e-commerce core extension", List.of("core"));
    }

    @Override
    public int order() {
        return 200;
    }

    @Override
    public List<String> contractResources() {
        return List.of("META-INF/contracts/mall-core.json");
    }

    @Override
    public void registerServices(ExtensionContext context) {
        Vertx vertx = context.requireService(Vertx.class);
        Redis redis = context.requireService(Redis.class);
        OutboxRepository outboxRepository = context.requireService(OutboxRepository.class);

        int bcryptCost = context.setting(BCRYPT_COST_KEY)
                .map(Integer::parseInt)
                .orElse(10);
        if (bcryptCost < 4 || bcryptCost > 15) {
            throw new IllegalArgumentException(BCRYPT_COST_KEY + " must be between 4 and 15");
        }
        PasswordHasher passwordHasher = new BCryptPasswordHasher(vertx, bcryptCost);
        context.registerService(PasswordHasher.class, passwordHasher);

        MallOutboxPort outboxPort = (conn, topic, bizKey, payloadJson, availableAt) ->
                outboxRepository.append(conn, new OutboxPublishRequest(
                        topic, bizKey, new JsonObject(payloadJson), availableAt,
                        OutboxPublishRequest.DEFAULT_MAX_RETRIES, null));
        context.registerService(MallOutboxPort.class, outboxPort);

        String mallJwtSecret = resolveSetting(context, MALL_JWT_SECRET_KEY);
        String baseJwtSecret = resolveSetting(context, BASE_JWT_SECRET_KEY);
        String redisPrefix = context.setting(REDIS_PREFIX_KEY).orElse("admin-platform:");
        int jwtTtlSeconds = context.setting(JWT_TTL_SECONDS_KEY)
                .map(Integer::parseInt)
                .orElse(28_800);

        var authenticator = new MallRealmAuthenticator(redis, redisPrefix, mallJwtSecret, baseJwtSecret, jwtTtlSeconds);
        context.registerAuthenticator(authenticator);
        context.registerService(MallRealmAuthenticator.class, authenticator);
    }

    @Override
    public void initialize(ExtensionContext context) {
        Pool pool = context.requireService(Pool.class);
        context.requireService(Redis.class);
        PasswordHasher passwordHasher = context.requireService(PasswordHasher.class);
        MallRealmAuthenticator authenticator = context.requireService(MallRealmAuthenticator.class);

        MerchantScopePolicy scopePolicy = context.requireService(MerchantScopePolicy.class);
        context.requireService(OrderSplitStrategy.class);
        context.requireService(PromoAllocationStrategy.class);
        context.requireService(SettlementStrategy.class);
        context.requireService(GovernancePolicy.class);

        var merchantGuard = new SqlMerchantGuard(scopePolicy);
        context.registerService(SqlMerchantGuard.class, merchantGuard);

        var memberService = MemberService.create(pool, passwordHasher, new BizIdGenerator());
        context.registerService(MemberService.class, memberService);

        this.httpHandlers = new MallHttpHandlers(memberService, authenticator);
        LOG.info("MallExtension initialized with scopePolicy={} and {} contract handlers",
                scopePolicy.getClass().getSimpleName(), httpHandlers.handlers().size());
    }

    @Override
    public Map<String, Function<RoutingContext, Future<?>>> contractHandlers() {
        return httpHandlers == null ? Map.of() : httpHandlers.handlers();
    }

    private static String resolveSetting(ExtensionContext context, String key) {
        return context.setting(key).orElseGet(() -> System.getenv(key));
    }

    private static final class BCryptPasswordHasher implements PasswordHasher {
        private final Vertx vertx;
        private final int cost;

        private BCryptPasswordHasher(Vertx vertx, int cost) {
            this.vertx = vertx;
            this.cost = cost;
        }

        @Override
        public Future<String> hash(String rawPassword) {
            return vertx.executeBlocking(() -> BCrypt.hashpw(rawPassword, BCrypt.gensalt(cost)), false);
        }

        @Override
        public Future<Boolean> matches(String rawPassword, String encodedHash) {
            return vertx.executeBlocking(() -> {
                if (rawPassword == null || encodedHash == null) {
                    return false;
                }
                String normalized = encodedHash.startsWith("$2b$") || encodedHash.startsWith("$2y$")
                        ? "$2a$" + encodedHash.substring(4)
                        : encodedHash;
                return BCrypt.checkpw(rawPassword, normalized);
            }, false);
        }
    }
}
