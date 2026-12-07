package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

final class MallSql {
    private MallSql() {}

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

    static Map<String, Object> jsonMap(Row row, String column) {
        Object val = row.getValue(column);
        if (val == null) {
            return null;
        }
        if (val instanceof JsonObject obj) {
            return obj.getMap();
        }
        if (val instanceof String str) {
            return str.isBlank() ? Map.of() : new JsonObject(str).getMap();
        }
        if (val instanceof Map<?, ?> map) {
            var copy = new LinkedHashMap<String, Object>();
            map.forEach((k, v) -> copy.put(String.valueOf(k), v));
            return copy;
        }
        throw new IllegalStateException("Unexpected JSON column value type: " + val.getClass());
    }

    static String encodeJson(Map<String, Object> map) {
        return map == null ? null : new JsonObject(map).encode();
    }

    static String encodeJsonArray(List<String> values) {
        return values == null ? null : new JsonArray(values).encode();
    }

    static List<String> jsonStringList(Row row, String column) {
        Object val = row.getValue(column);
        if (val == null) {
            return null;
        }
        JsonArray arr;
        if (val instanceof JsonArray ja) {
            arr = ja;
        } else if (val instanceof String str) {
            if (str.isBlank()) {
                return List.of();
            }
            arr = new JsonArray(str);
        } else if (val instanceof List<?> list) {
            var out = new ArrayList<String>(list.size());
            for (Object o : list) {
                if (o != null) {
                    out.add(String.valueOf(o));
                }
            }
            return List.copyOf(out);
        } else {
            throw new IllegalStateException("Unexpected JSON array column value type: " + val.getClass());
        }
        var out = new ArrayList<String>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            String s = arr.getString(i);
            if (s != null) {
                out.add(s);
            }
        }
        return List.copyOf(out);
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
        } catch (MallException error) {
            return Future.failedFuture(error);
        }
    }

    static void require(boolean valid, String field, String message) {
        if (!valid) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, field, message);
        }
    }

    static String requireNonBlank(String value, String field, int maxLength) {
        require(value != null && !value.isBlank(), field, field + " is required");
        String trimmed = value.strip();
        require(trimmed.codePointCount(0, trimmed.length()) <= maxLength,
                field, field + " exceeds " + maxLength + " characters");
        return trimmed;
    }

    static String escapeLike(String keyword) {
        return keyword.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
