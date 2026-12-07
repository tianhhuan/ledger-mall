package io.ledgermall.extension;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.internal.NotificationTemplateRenderer;
import io.ledgermall.core.model.NotificationDeliveryLog;
import io.ledgermall.core.model.NotificationTemplate;
import io.ledgermall.core.service.NotificationService;
import io.ledgermall.core.service.NotificationTemplateService;
import io.ledgermall.core.spi.NotificationChannelSender;
import io.ledgermall.core.spi.NotificationChannelSender.NotificationDispatchCommand;
import io.ledgermall.core.spi.NotificationDeliveryException;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Coordinates admin test-sends, manual retries, channel runtime status inspection (with secret masking),
 * and periodic exponential-backoff retries for failed external notification deliveries.
 */
public final class MallNotificationDeliveryOpsService {

    private static final Logger LOG = LoggerFactory.getLogger(MallNotificationDeliveryOpsService.class);

    private final Vertx vertx;
    private final NotificationTemplateService templateService;
    private final Map<String, NotificationChannelSender> sendersByChannel;
    private final boolean retryEnabled;
    private final long retryIntervalSeconds;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Long timerId;

    public MallNotificationDeliveryOpsService(
            Vertx vertx,
            NotificationTemplateService templateService,
            List<NotificationChannelSender> senders,
            boolean retryEnabled,
            long retryIntervalSeconds) {
        this.vertx = Objects.requireNonNull(vertx, "vertx");
        this.templateService = Objects.requireNonNull(templateService, "templateService");
        Objects.requireNonNull(senders, "senders");
        Map<String, NotificationChannelSender> map = new LinkedHashMap<>();
        for (NotificationChannelSender sender : senders) {
            map.put(sender.channelCode(), sender);
        }
        this.sendersByChannel = Map.copyOf(map);
        this.retryEnabled = retryEnabled;
        this.retryIntervalSeconds = Math.max(5L, retryIntervalSeconds);
    }

    public void start() {
        if (!retryEnabled || timerId != null) {
            return;
        }
        timerId = vertx.setPeriodic(retryIntervalSeconds * 1000L, id -> runPendingRetriesOnce());
    }

    public void stop() {
        Long id = timerId;
        if (id != null) {
            vertx.cancelTimer(id);
            timerId = null;
        }
    }

    public List<ChannelStatus> listChannelStatuses() {
        List<ChannelStatus> list = new ArrayList<>(sendersByChannel.size());
        for (NotificationChannelSender sender : sendersByChannel.values()) {
            list.add(new ChannelStatus(
                    sender.channelCode(),
                    sender.provider(),
                    sender.isConfigured(),
                    sender.isSandboxMode(),
                    sender.maskedEndpoint()));
        }
        return list;
    }

    public Future<TestSendResult> testSendTemplate(
            String tenantId,
            String eventType,
            String channel,
            String recipientRealm,
            long recipientId,
            String target,
            String bizNo,
            JsonObject variables) {
        NotificationChannelSender sender = sendersByChannel.get(channel);
        if (sender == null) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "channel", "Unsupported notification channel: " + channel));
        }
        String effectiveRealm = (recipientRealm == null || recipientRealm.isBlank())
                ? NotificationService.REALM_ADMIN : recipientRealm.trim();
        long effectiveRecipientId = recipientId > 0L ? recipientId : 1L;
        String effectiveBizNo = (bizNo == null || bizNo.isBlank())
                ? "TEST-" + UUID.randomUUID().toString().substring(0, 8) : bizNo.trim();

        return templateService.findTemplate(tenantId, eventType, channel)
                .compose(optTpl -> {
                    NotificationTemplate tpl = optTpl.orElseThrow(() -> new MallException(
                            MallErrorCode.NOTIFICATION_NOT_FOUND, "template",
                            "Notification template not found for " + eventType + "/" + channel));
                    JsonObject payload = variables == null ? new JsonObject() : variables.copy();
                    if (target != null && !target.isBlank()) {
                        payload.put("_target", target.trim());
                    }
                    if (tpl.smsTemplateCode() != null) {
                        payload.put("_smsTemplateCode", tpl.smsTemplateCode());
                    }
                    if (tpl.signName() != null) {
                        payload.put("_signName", tpl.signName());
                    }
                    if (tpl.webhookTarget() != null) {
                        payload.put("_webhookTarget", tpl.webhookTarget());
                    }
                    String idemKey = "TEST:" + eventType + ":" + channel + ":" + UUID.randomUUID();
                    NotificationDispatchCommand baseCmd = new NotificationDispatchCommand(
                            tenantId, effectiveRealm, effectiveRecipientId, eventType, effectiveBizNo,
                            tpl.titleTemplate(), tpl.contentTemplate(), payload, idemKey);
                    Map<String, Object> extra = new LinkedHashMap<>();
                    if (variables != null) {
                        extra.putAll(variables.getMap());
                    }
                    String renderedTitle = NotificationTemplateRenderer.render(tpl.titleTemplate(), baseCmd, extra);
                    String renderedContent = NotificationTemplateRenderer.render(tpl.contentTemplate(), baseCmd, extra);
                    NotificationDispatchCommand cmd = new NotificationDispatchCommand(
                            tenantId, effectiveRealm, effectiveRecipientId, eventType, effectiveBizNo,
                            renderedTitle.isBlank() ? tpl.titleTemplate() : renderedTitle,
                            renderedContent.isBlank() ? tpl.contentTemplate() : renderedContent,
                            payload, idemKey);

                    long startNs = System.nanoTime();
                    if (NotificationTemplateService.CHANNEL_IN_APP.equals(channel)) {
                        return sender.send(cmd)
                                .map(ignored -> new TestSendResult(
                                        true, channel, sender.provider(), elapsedMs(startNs),
                                        cmd.title(), cmd.content(), null, null, null))
                                .recover(err -> Future.succeededFuture(new TestSendResult(
                                        false, channel, sender.provider(), elapsedMs(startNs),
                                        cmd.title(), cmd.content(), extractErrorCode(err), err.getMessage(), null)));
                    }
                    return MallNotificationOutboxHandler.resolveTargetHint(sender, cmd)
                            .recover(err -> Future.succeededFuture(null))
                            .compose(targetHint -> sender.send(cmd)
                                    .compose(ignored -> templateService.recordDeliverySuccess(
                                            tenantId, eventType, channel, effectiveRealm, effectiveRecipientId,
                                            targetHint, effectiveBizNo, idemKey, cmd.title(), cmd.content(),
                                            payload, sender.provider(), elapsedMs(startNs)))
                                    .map(log -> new TestSendResult(
                                            true, channel, sender.provider(), log.latencyMs(),
                                            cmd.title(), cmd.content(), null, null, Long.toUnsignedString(log.id())))
                                    .recover(err -> {
                                        int latencyMs = elapsedMs(startNs);
                                        String errCode = extractErrorCode(err);
                                        boolean retryable = !(err instanceof NotificationDeliveryException nde)
                                                || nde.retryable();
                                        return templateService.recordDeliveryFailure(
                                                        tenantId, eventType, channel, effectiveRealm,
                                                        effectiveRecipientId, targetHint, effectiveBizNo, idemKey,
                                                        cmd.title(), cmd.content(), payload, sender.provider(),
                                                        latencyMs, errCode, err.getMessage(), retryable)
                                                .map(log -> new TestSendResult(
                                                        false, channel, sender.provider(), log.latencyMs(),
                                                        cmd.title(), cmd.content(), errCode, err.getMessage(),
                                                        Long.toUnsignedString(log.id())));
                                    }));
                });
    }

    public Future<NotificationDeliveryLog> retryDeliveryLog(String tenantId, long logId) {
        return templateService.getDeliveryLog(tenantId, logId)
                .compose(log -> {
                    if (NotificationTemplateService.STATUS_SENT.equals(log.status())) {
                        return Future.succeededFuture(log);
                    }
                    return executeRetry(log);
                });
    }

    public Future<Integer> runPendingRetriesOnce() {
        if (!running.compareAndSet(false, true)) {
            return Future.succeededFuture(0);
        }
        return templateService.findPendingRetries(50)
                .compose(logs -> {
                    if (logs.isEmpty()) {
                        return Future.succeededFuture(0);
                    }
                    List<Future<NotificationDeliveryLog>> futures = new ArrayList<>(logs.size());
                    for (NotificationDeliveryLog log : logs) {
                        futures.add(executeRetry(log).recover(err -> {
                            LOG.warn("Scheduled retry failed for deliveryLogId={}", log.id(), err);
                            return Future.succeededFuture(log);
                        }));
                    }
                    return Future.join(futures).map(ignored -> logs.size());
                })
                .eventually(() -> {
                    running.set(false);
                    return Future.succeededFuture();
                });
    }

    private Future<NotificationDeliveryLog> executeRetry(NotificationDeliveryLog log) {
        NotificationChannelSender sender = sendersByChannel.get(log.channel());
        if (sender == null) {
            return templateService.markRetryFailure(
                    log.id(), 0, log.provider(), "CHANNEL_UNAVAILABLE",
                    "No sender registered for channel: " + log.channel(), false);
        }
        NotificationDispatchCommand cmd = new NotificationDispatchCommand(
                log.tenantId(),
                log.recipientRealm(),
                log.recipientId(),
                log.eventType(),
                log.bizNo(),
                log.title(),
                log.content(),
                log.payloadJson(),
                log.idempotencyKey());
        long startNs = System.nanoTime();
        return sender.send(cmd)
                .compose(ignored -> templateService.markRetrySuccess(log.id(), elapsedMs(startNs), sender.provider()))
                .recover(err -> {
                    int latencyMs = elapsedMs(startNs);
                    String errCode = extractErrorCode(err);
                    boolean retryable = !(err instanceof NotificationDeliveryException nde) || nde.retryable();
                    return templateService.markRetryFailure(
                            log.id(), latencyMs, sender.provider(), errCode, err.getMessage(), retryable);
                });
    }

    private static String extractErrorCode(Throwable err) {
        if (err instanceof NotificationDeliveryException nde) {
            return nde.errorCode();
        }
        return "DELIVERY_FAILED";
    }

    private static int elapsedMs(long startNs) {
        long ms = (System.nanoTime() - startNs) / 1_000_000L;
        return (int) Math.max(0L, Math.min(ms, Integer.MAX_VALUE));
    }

    public record ChannelStatus(
            String channel,
            String provider,
            boolean configured,
            boolean sandboxMode,
            String maskedEndpoint
    ) {
    }

    public record TestSendResult(
            boolean success,
            String channel,
            String provider,
            int latencyMs,
            String renderedTitle,
            String renderedContent,
            String errorCode,
            String errorMessage,
            String deliveryLogId
    ) {
    }
}
