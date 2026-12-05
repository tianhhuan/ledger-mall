package io.ledgermall.b2b2c;

import io.vertx.core.Future;
import io.vertx.mysqlclient.MySQLClient;
import io.vertx.mysqlclient.MySQLException;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.RowSet;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

final class B2b2cSql {
    private B2b2cSql() {}

    static Future<RowSet<Row>> query(SqlClient client, String sql, Object... args) {
        return client.preparedQuery(sql).execute(Tuple.wrap(args));
    }

    static Future<Row> first(SqlClient client, String sql, Object... args) {
        return query(client, sql, args).map(rows -> rows.size() == 0 ? null : rows.iterator().next());
    }

    static <T> List<T> rows(RowSet<Row> rows, Function<Row, T> mapper) {
        var result = new ArrayList<T>(rows.size());
        rows.forEach(row -> result.add(mapper.apply(row)));
        return result;
    }

    static long insertedId(RowSet<Row> result) {
        return result.property(MySQLClient.LAST_INSERTED_ID);
    }

    static boolean duplicate(Throwable cause) {
        return cause instanceof MySQLException sql && sql.getErrorCode() == 1062;
    }

    static boolean duplicateConstraint(Throwable cause, String constraintName) {
        return cause instanceof MySQLException sql
                && sql.getErrorCode() == 1062
                && sql.getMessage() != null
                && sql.getMessage().contains(constraintName);
    }

    static Instant instant(Row row, String column) {
        LocalDateTime dt = row.getLocalDateTime(column);
        return dt == null ? null : dt.toInstant(ZoneOffset.UTC);
    }

    static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);
    }

    static LocalDateTime now() {
        return utc(Instant.now());
    }

    static <T> Future<T> checked(Supplier<Future<T>> operation) {
        try {
            return operation.get();
        } catch (B2b2cException error) {
            return Future.failedFuture(error);
        }
    }

    static void require(boolean valid, String field, String message) {
        if (!valid) {
            throw new B2b2cException(B2b2cErrorCode.INVALID_ARGUMENT, field, message);
        }
    }

    static String requireNonBlank(String value, String field, int maxLength) {
        require(value != null && !value.isBlank(), field, field + " is required");
        String trimmed = value.strip();
        require(trimmed.codePointCount(0, trimmed.length()) <= maxLength,
                field, field + " exceeds " + maxLength + " characters");
        return trimmed;
    }

    static String normalizeOptional(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.strip();
        require(trimmed.codePointCount(0, trimmed.length()) <= maxLength,
                field, field + " exceeds " + maxLength + " characters");
        return trimmed;
    }
}
