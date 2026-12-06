package io.ledgermall.core.service;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServerRequest;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pure async request body stream reader into memory with hard size cap (never buffers to temp disk).
 */
public final class MediaStreamReader {
    private MediaStreamReader() {}

    public static Future<Buffer> readIntoMemory(HttpServerRequest request, long maxBytes) {
        Buffer buffer = Buffer.buffer();
        AtomicBoolean completed = new AtomicBoolean(false);
        Promise<Buffer> promise = Promise.promise();
        request.handler(chunk -> {
            if (completed.get()) {
                return;
            }
            if ((long) buffer.length() + chunk.length() > maxBytes) {
                completed.set(true);
                promise.tryFail(new MallException(
                        MallErrorCode.MEDIA_SIZE_EXCEEDED, "file",
                        "File size exceeds limit of " + maxBytes + " bytes"));
                return;
            }
            buffer.appendBuffer(chunk);
        });
        request.exceptionHandler(err -> {
            if (completed.compareAndSet(false, true)) {
                promise.tryFail(err);
            }
        });
        request.endHandler(v -> {
            if (completed.compareAndSet(false, true)) {
                promise.tryComplete(buffer);
            }
        });
        request.resume();
        return promise.future();
    }
}
