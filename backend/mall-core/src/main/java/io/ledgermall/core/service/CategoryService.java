package io.ledgermall.core.service;

import io.ledgermall.core.command.CreateCategoryCommand;
import io.ledgermall.core.command.UpdateCategoryCommand;
import io.ledgermall.core.internal.DefaultCategoryService;
import io.ledgermall.core.model.Category;
import io.ledgermall.core.model.CategoryTreeNode;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;

/**
 * Product category management and active tree query contract in mall-core.
 */
public interface CategoryService {
    Future<Category> create(MallScope scope, CreateCategoryCommand command);

    Future<Category> update(MallScope scope, UpdateCategoryCommand command);

    Future<List<Category>> listAdmin(MallScope scope);

    Future<List<CategoryTreeNode>> listActiveTree(MallScope scope);

    static CategoryService create(Pool pool) {
        return new DefaultCategoryService(pool);
    }
}
