package io.ledgermall.core.service;

import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.sqlclient.Cursor;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.RowSet;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.function.Function;

/**
 * Shared Vert.x SQL-cursor streaming CSV exporter aligned with LedgerGate {@code LedgerCsv}
 * (UTF-8 BOM, RFC-4180 quoting, spreadsheet formula-injection escaping, backpressure &amp; abort handling).
 */
public final class MallCsvStream {
    public static final String UTF8_BOM = "\uFEFF";
    private static final int BATCH_SIZE = 500;
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);

    private MallCsvStream() {}

    public static String row(String... cells) {
        return String.join(",", cells) + "\r\n";
    }

    public static String text(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if ("=+-@\t\r".indexOf(character) >= 0) {
                value = "'" + value;
                break;
            }
            if (!Character.isWhitespace(character) && !Character.isSpaceChar(character)) {
                break;
            }
        }
        if (value.indexOf(',') >= 0 || value.indexOf('"') >= 0
                || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
            return '"' + value.replace("\"", "\"\"") + '"';
        }
        return value;
    }

    public static String cents(Long minor) {
        return minor == null ? "0" : Long.toString(minor);
    }

    public static String yuan(Long minor) {
        if (minor == null) {
            return "0.00";
        }
        long abs = Math.abs(minor);
        long whole = abs / 100L;
        long frac = abs % 100L;
        return (minor < 0L ? "-" : "") + whole + "." + (frac < 10L ? "0" + frac : Long.toString(frac));
    }

    public static String utcCell(Row row, String column) {
        LocalDateTime dt = row.getLocalDateTime(column);
        return dt == null ? "" : UTC_MILLIS.format(dt.toInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS));
    }

    public static Future<Void> stream(Pool pool,
                                      String sql,
                                      Tuple args,
                                      String filename,
                                      String headerRow,
                                      boolean bom,
                                      HttpServerResponse response,
                                      Function<Row, String> rowFormatter) {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(sql, "sql");
        Objects.requireNonNull(args, "args");
        Objects.requireNonNull(filename, "filename");
        Objects.requireNonNull(headerRow, "headerRow");
        Objects.requireNonNull(response, "response");
        Objects.requireNonNull(rowFormatter, "rowFormatter");

        String safeFilename = filename.replaceAll("[^A-Za-z0-9._-]", "_");
        var stream = new Export(response, rowFormatter);
        return pool.withConnection(conn -> conn.prepare(sql).compose(statement -> {
            Cursor cursor = statement.cursor(args);
            if (stream.aborted()) {
                return statement.close();
            }
            return cursor.read(BATCH_SIZE).compose(rows -> {
                if (stream.aborted()) {
                    return Future.succeededFuture();
                }
                response.setStatusCode(200).setChunked(true)
                        .putHeader("Content-Type", "text/csv; charset=utf-8")
                        .putHeader("Content-Disposition", "attachment; filename=\"" + safeFilename + "\"")
                        .putHeader("Cache-Control", "no-store")
                        .putHeader("X-Content-Type-Options", "nosniff");
                String prefix = bom ? UTF8_BOM : "";
                return stream.write(Buffer.buffer(prefix + headerRow))
                        .compose(ignored -> stream.batch(cursor, rows))
                        .compose(ignored -> stream.aborted() ? Future.succeededFuture() : response.end());
            }).eventually(cursor::close).eventually(statement::close);
        })).recover(cause -> {
            if (stream.aborted()) {
                return Future.succeededFuture();
            }
            if (response.headWritten()) {
                response.reset();
            }
            return Future.failedFuture(cause);
        });
    }

    public static String todaySuffix() {
        return Instant.now().atOffset(ZoneOffset.UTC).toLocalDate().toString();
    }

    private static final class Export {
        private final HttpServerResponse response;
        private final Function<Row, String> rowFormatter;
        private boolean disconnected;
        private Promise<Void> waiting;

        private Export(HttpServerResponse response, Function<Row, String> rowFormatter) {
            this.response = response;
            this.rowFormatter = rowFormatter;
            response.closeHandler(ignored -> abort());
            response.exceptionHandler(ignored -> abort());
        }

        private void abort() {
            disconnected = true;
            if (waiting != null) {
                response.drainHandler(null);
                waiting.tryComplete();
                waiting = null;
            }
        }

        private boolean aborted() {
            return disconnected || response.closed() || response.ended();
        }

        private Future<Void> batch(Cursor cursor, RowSet<Row> rows) {
            if (aborted() || rows.size() == 0) {
                return Future.succeededFuture();
            }
            var chunk = Buffer.buffer();
            for (Row row : rows) {
                chunk.appendString(rowFormatter.apply(row));
            }
            return write(chunk).compose(ignored -> !aborted() && cursor.hasMore()
                    ? cursor.read(BATCH_SIZE).compose(next -> batch(cursor, next))
                    : Future.succeededFuture());
        }

        private Future<Void> write(Buffer chunk) {
            if (aborted()) {
                return Future.succeededFuture();
            }
            return response.write(chunk).compose(ignored -> {
                if (aborted() || !response.writeQueueFull()) {
                    return Future.succeededFuture();
                }
                waiting = Promise.promise();
                response.drainHandler(v -> {
                    if (waiting != null) {
                        Promise<Void> promise = waiting;
                        waiting = null;
                        response.drainHandler(null);
                        promise.tryComplete();
                    }
                });
                return waiting.future();
            });
        }
    }
}
