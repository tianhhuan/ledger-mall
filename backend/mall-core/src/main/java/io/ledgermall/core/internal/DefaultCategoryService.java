package io.ledgermall.core.internal;

import io.ledgermall.core.command.CreateCategoryCommand;
import io.ledgermall.core.command.UpdateCategoryCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.Category;
import io.ledgermall.core.model.CategoryStatus;
import io.ledgermall.core.model.CategoryTreeNode;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.service.CategoryService;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

/**
 * Default reactive implementation of {@link CategoryService}.
 */
public final class DefaultCategoryService implements CategoryService {
    private static final int MAX_DEPTH = 3;

    private final Pool pool;
    private final CategoryRepository repository = new CategoryRepository();

    public DefaultCategoryService(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    @Override
    public Future<Category> create(MallScope scope, CreateCategoryCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            if (!scope.isAdminPlatform()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.MERCHANT_SCOPE_DENIED, "Only platform admin can create categories"));
            }
            require(command.parentId() >= 0, "parentId", "parentId must be >= 0");
            String code = requireNonBlank(command.categoryCode(), "categoryCode", 64);
            String name = requireNonBlank(command.name(), "name", 100);

            return pool.withTransaction(conn -> {
                Future<ParentMeta> parentFuture;
                if (command.parentId() == 0) {
                    parentFuture = Future.succeededFuture(new ParentMeta(1, "/"));
                } else {
                    parentFuture = repository.findById(conn, scope.tenantId(), command.parentId()).map(parent -> {
                        if (parent == null) {
                            throw new MallException(MallErrorCode.CATEGORY_NOT_FOUND, "parentId",
                                    "Parent category does not exist: " + command.parentId());
                        }
                        if (parent.level() >= MAX_DEPTH) {
                            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "parentId",
                                    "Category hierarchy cannot exceed level " + MAX_DEPTH);
                        }
                        return new ParentMeta(parent.level() + 1, parent.path());
                    });
                }
                return parentFuture.compose(meta -> repository.insert(
                        conn, scope.tenantId(), command.parentId(), meta.parentPath(),
                        code, name, meta.level(), command.sortOrder()));
            }).recover(cause -> {
                if (duplicate(cause)) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.CATEGORY_CODE_EXISTS, "categoryCode",
                            "Category code already exists: " + code));
                }
                return Future.failedFuture(cause);
            });
        });
    }

    @Override
    public Future<Category> update(MallScope scope, UpdateCategoryCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            if (!scope.isAdminPlatform()) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.MERCHANT_SCOPE_DENIED, "Only platform admin can update categories"));
            }
            require(command.categoryId() > 0, "categoryId", "categoryId must be positive");
            String name = requireNonBlank(command.name(), "name", 100);
            require(command.status() != null, "status", "status is required");
            require(command.version() >= 1, "version", "version must be >= 1");

            return pool.withTransaction(conn -> repository.update(
                    conn, scope.tenantId(), command.categoryId(), name,
                    command.sortOrder(), command.status(), command.version()));
        });
    }

    @Override
    public Future<List<Category>> listAdmin(MallScope scope) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            if (!scope.isAdminPlatform() && scope.channel() != MallChannel.MERCHANT_PORTAL) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.MERCHANT_SCOPE_DENIED, "Admin or merchant portal scope required"));
            }
            return repository.listAll(pool, scope.tenantId());
        });
    }

    @Override
    public Future<List<CategoryTreeNode>> listActiveTree(MallScope scope) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            return repository.listActive(pool, scope.tenantId()).map(DefaultCategoryService::buildActiveTree);
        });
    }

    /**
     * Builds an immutable nested tree of active categories; descendants of disabled parents are omitted.
     */
    public static List<CategoryTreeNode> buildActiveTree(List<Category> categories) {
        Map<Long, List<Category>> childrenByParent = new LinkedHashMap<>();
        for (Category category : categories) {
            if (category.status() != CategoryStatus.ACTIVE) {
                continue;
            }
            childrenByParent.computeIfAbsent(category.parentId(), ignored -> new ArrayList<>()).add(category);
        }
        return buildNodes(0L, childrenByParent);
    }

    private static List<CategoryTreeNode> buildNodes(long parentId, Map<Long, List<Category>> childrenByParent) {
        List<Category> children = childrenByParent.get(parentId);
        if (children == null || children.isEmpty()) {
            return List.of();
        }
        var result = new ArrayList<CategoryTreeNode>(children.size());
        for (Category child : children) {
            result.add(new CategoryTreeNode(child, buildNodes(child.id(), childrenByParent)));
        }
        return List.copyOf(result);
    }

    private record ParentMeta(int level, String parentPath) {}
}
