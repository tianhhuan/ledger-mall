package io.ledgermall.extension;

import io.ledgermall.core.service.NotificationTemplateService;
import io.ledgermall.core.spi.NotificationChannelSender;
import io.ledgermall.core.spi.NotificationDeliveryException;
import io.ledgermall.extension.NotificationChannelConfigLoader.EmailConfig;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.core.net.NetClient;
import io.vertx.core.net.NetClientOptions;
import io.vertx.core.net.NetSocket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;

/**
 * Asynchronous SMTP email notification adapter with {@code MOCK} sandbox mode.
 */
public final class EmailNotificationSender implements NotificationChannelSender {

    private final Vertx vertx;
    private final NetClient netClient;
    private final EmailConfig config;

    public EmailNotificationSender(Vertx vertx, EmailConfig config) {
        this.vertx = Objects.requireNonNull(vertx, "vertx");
        this.config = Objects.requireNonNull(config, "config");
        this.netClient = vertx.createNetClient(new NetClientOptions()
                .setConnectTimeout(config.timeoutMs())
                .setIdleTimeout(Math.max(1, config.timeoutMs() / 1000)));
    }

    @Override
    public String channelCode() {
        return NotificationTemplateService.CHANNEL_EMAIL;
    }

    @Override
    public String provider() {
        return config.provider();
    }

    @Override
    public boolean isConfigured() {
        return config.isConfigured();
    }

    @Override
    public boolean isSandboxMode() {
        return config.isSandboxMode();
    }

    @Override
    public String maskedEndpoint() {
        if (config.isSandboxMode()) {
            return "mock://email-sandbox";
        }
        return config.smtpHost() == null ? null : "smtp://" + config.smtpHost() + ":" + config.smtpPort();
    }

    @Override
    public Future<Void> send(NotificationDispatchCommand command) {
        if (command == null) {
            return Future.failedFuture(new NotificationDeliveryException("INVALID_COMMAND", "command is required", false));
        }
        String email = resolveEmail(command);
        if (config.isSandboxMode()) {
            return Future.succeededFuture();
        }
        if (!config.isConfigured()) {
            return Future.failedFuture(new NotificationDeliveryException(
                    "EMAIL_NOT_CONFIGURED", "SMTP host is not configured", false));
        }
        if (email == null || !email.contains("@")) {
            return Future.failedFuture(new NotificationDeliveryException(
                    "EMAIL_TARGET_MISSING", "Recipient email address is missing or invalid", false));
        }
        return sendSmtp(command, email);
    }

    String resolveTargetHint(NotificationDispatchCommand command) {
        String email = resolveEmail(command);
        if (email != null) {
            return NotificationChannelConfigLoader.maskEmail(email);
        }
        return config.isSandboxMode() ? "mock:" + command.recipientRealm() + ":" + command.recipientId() : null;
    }

    private String resolveEmail(NotificationDispatchCommand command) {
        JsonObject payload = command.payloadJson();
        if (payload == null) {
            return null;
        }
        for (String key : new String[]{"email", "_target"}) {
            String val = payload.getString(key);
            if (val != null && !val.isBlank()) {
                return val.trim();
            }
        }
        return null;
    }

    private Future<Void> sendSmtp(NotificationDispatchCommand command, String toEmail) {
        Promise<Void> promise = Promise.promise();
        long timerId = vertx.setTimer(config.timeoutMs(), id -> promise.tryFail(
                new NotificationDeliveryException("TIMEOUT", "SMTP delivery timed out", true)));

        netClient.connect(config.smtpPort(), config.smtpHost())
                .onFailure(err -> {
                    vertx.cancelTimer(timerId);
                    promise.tryFail(new NotificationDeliveryException("SMTP_CONNECT_FAILED", err.getMessage(), true, err));
                })
                .onSuccess(socket -> runSmtpConversation(socket, command, toEmail)
                        .onComplete(ar -> {
                            vertx.cancelTimer(timerId);
                            socket.close();
                            if (ar.succeeded()) {
                                promise.tryComplete();
                            } else {
                                promise.tryFail(ar.cause());
                            }
                        }));
        return promise.future();
    }

    private Future<Void> runSmtpConversation(NetSocket socket, NotificationDispatchCommand command, String toEmail) {
        SmtpReader reader = new SmtpReader(socket);
        return reader.expectCode(220)
                .compose(ignored -> sendCmd(socket, reader, "EHLO ledgermall.local", 250))
                .compose(ignored -> authenticateIfNeeded(socket, reader))
                .compose(ignored -> sendCmd(socket, reader, "MAIL FROM:<" + config.fromAddress() + ">", 250))
                .compose(ignored -> sendCmd(socket, reader, "RCPT TO:<" + toEmail + ">", 250))
                .compose(ignored -> sendCmd(socket, reader, "DATA", 354))
                .compose(ignored -> {
                    String subjectEncoded = "=?UTF-8?B?"
                            + Base64.getEncoder().encodeToString(command.title().getBytes(StandardCharsets.UTF_8))
                            + "?=";
                    String body = "From: <" + config.fromAddress() + ">\r\n"
                            + "To: <" + toEmail + ">\r\n"
                            + "Subject: " + subjectEncoded + "\r\n"
                            + "Content-Type: text/plain; charset=UTF-8\r\n"
                            + "\r\n"
                            + command.content().replace("\n.", "\n..")
                            + "\r\n.\r\n";
                    return socket.write(body).compose(v -> reader.expectCode(250));
                })
                .compose(ignored -> sendCmd(socket, reader, "QUIT", 221))
                .mapEmpty();
    }

    private Future<Void> authenticateIfNeeded(NetSocket socket, SmtpReader reader) {
        if (config.username() == null || config.password() == null) {
            return Future.succeededFuture();
        }
        String token = Base64.getEncoder().encodeToString(
                ("\0" + config.username() + "\0" + config.password()).getBytes(StandardCharsets.UTF_8));
        return sendCmd(socket, reader, "AUTH PLAIN " + token, 235);
    }

    private Future<Void> sendCmd(NetSocket socket, SmtpReader reader, String cmd, int expectedCode) {
        return socket.write(cmd + "\r\n").compose(v -> reader.expectCode(expectedCode));
    }

    private static final class SmtpReader {
        private final StringBuilder buffer = new StringBuilder();
        private Promise<Integer> pending;

        SmtpReader(NetSocket socket) {
            socket.handler(buf -> {
                buffer.append(buf.toString(StandardCharsets.UTF_8));
                tryComplete();
            });
            socket.exceptionHandler(err -> {
                if (pending != null) {
                    Promise<Integer> p = pending;
                    pending = null;
                    p.tryFail(new NotificationDeliveryException("SMTP_IO_ERROR", err.getMessage(), true, err));
                }
            });
        }

        Future<Void> expectCode(int expected) {
            Promise<Integer> p = Promise.promise();
            this.pending = p;
            tryComplete();
            return p.future().compose(code -> {
                if (code == expected || (expected == 250 && code >= 250 && code < 260)) {
                    return Future.succeededFuture();
                }
                boolean retryable = code >= 400 && code < 500;
                return Future.failedFuture(new NotificationDeliveryException(
                        "SMTP_" + code, "Unexpected SMTP response code: " + code, retryable));
            });
        }

        private void tryComplete() {
            if (pending == null) {
                return;
            }
            int idx;
            while ((idx = buffer.indexOf("\r\n")) >= 0) {
                String line = buffer.substring(0, idx);
                buffer.delete(0, idx + 2);
                if (line.length() >= 4 && line.charAt(3) == '-') {
                    continue;
                }
                if (line.length() >= 3) {
                    try {
                        int code = Integer.parseInt(line.substring(0, 3));
                        Promise<Integer> p = pending;
                        pending = null;
                        p.tryComplete(code);
                        return;
                    } catch (NumberFormatException ignored) {
                        // continue reading
                    }
                }
            }
        }
    }
}
