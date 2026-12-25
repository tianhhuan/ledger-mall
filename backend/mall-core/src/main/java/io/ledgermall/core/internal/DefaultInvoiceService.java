package io.ledgermall.core.internal;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.InvoiceRequest;
import io.ledgermall.core.model.InvoiceStatus;
import io.ledgermall.core.model.InvoiceTitleType;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MemberInvoiceTitle;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.service.InvoiceService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.ElectronicInvoiceGateway;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

public final class DefaultInvoiceService implements InvoiceService {

    private static final int MAX_TITLES_PER_MEMBER = 20;
    private static final String TITLE_COLUMNS = """
            id, tenant_id, member_id, title_type, title_name, tax_no,
            register_address, register_phone, bank_name, bank_account,
            is_default, version, created_at, updated_at
            """;
    private static final String INVOICE_COLUMNS = """
            id, tenant_id, invoice_no, order_id, order_no, member_id, merchant_id,
            title_type, title_name, tax_no, register_address, register_phone,
            bank_name, bank_account, buyer_email, amount_cents, status,
            pdf_object_key, pdf_url, invoice_code, invoice_number,
            red_invoice_code, red_invoice_number, red_pdf_object_key, red_pdf_url,
            gateway_code, gateway_serial_no, reject_reason, operator_type, operator_id,
            issued_at, red_flush_required_at, red_flushed_at, rejected_at,
            version, created_at, updated_at
            """;

    private final Pool pool;
    private final SqlMerchantGuard merchantGuard;
    private final MallOutboxPort outboxPort;
    private final BizIdGenerator idGenerator;
    private final OrderRepository orderRepository = new OrderRepository();
    private final Map<String, ElectronicInvoiceGateway> gateways = new LinkedHashMap<>();

    public DefaultInvoiceService(
            Pool pool,
            MerchantScopePolicy scopePolicy,
            MallOutboxPort outboxPort,
            BizIdGenerator idGenerator,
            List<ElectronicInvoiceGateway> gatewayList) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.merchantGuard = new SqlMerchantGuard(Objects.requireNonNull(scopePolicy, "scopePolicy"));
        this.outboxPort = outboxPort != null ? outboxPort : (conn, topic, key, payload, nextRetry) -> Future.succeededFuture();
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
        registerGateway(new ManualUploadElectronicInvoiceGateway());
        registerGateway(new MockElectronicInvoiceGateway());
        if (gatewayList != null) {
            for (ElectronicInvoiceGateway gw : gatewayList) {
                if (gw != null) {
                    registerGateway(gw);
                }
            }
        }
    }

    private void registerGateway(ElectronicInvoiceGateway gateway) {
        gateways.put(gateway.gatewayCode().strip().toUpperCase(Locale.ROOT), gateway);
    }

    @Override
    public Future<List<MemberInvoiceTitle>> listMemberTitles(MallScope scope) {
        return checked(() -> {
            long memberId = requireMemberId(scope);
            String tenantId = scope.tenantId();
            return query(pool, "SELECT " + TITLE_COLUMNS + """
                    FROM mall_member_invoice_title
                    WHERE tenant_id = ? AND member_id = ? AND deleted_at IS NULL
                    ORDER BY is_default DESC, updated_at DESC, id DESC
                    """, tenantId, memberId).map(rs -> rows(rs, DefaultInvoiceService::mapTitle));
        });
    }

    @Override
    public Future<MemberInvoiceTitle> createMemberTitle(MallScope scope, SaveInvoiceTitleCommand command) {
        return checked(() -> {
            long memberId = requireMemberId(scope);
            String tenantId = scope.tenantId();
            ValidatedTitle validated = validateTitleCommand(command);
            return pool.withTransaction(conn -> first(conn, """
                    SELECT COUNT(*) AS cnt FROM mall_member_invoice_title
                    WHERE tenant_id = ? AND member_id = ? AND deleted_at IS NULL
                    """, tenantId, memberId).compose(cntRow -> {
                long count = cntRow == null ? 0L : cntRow.getLong("cnt");
                if (count >= MAX_TITLES_PER_MEMBER) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.INVALID_ARGUMENT, "title",
                            "Maximum " + MAX_TITLES_PER_MEMBER + " invoice titles allowed per member"));
                }
                boolean makeDefault = count == 0L || validated.isDefault();
                Future<Void> clearFuture = makeDefault
                        ? clearDefaultTitle(conn, tenantId, memberId)
                        : Future.succeededFuture();
                return clearFuture.compose(v -> query(conn, """
                        INSERT INTO mall_member_invoice_title (
                            tenant_id, member_id, title_type, title_name, tax_no,
                            register_address, register_phone, bank_name, bank_account, is_default
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, tenantId, memberId, validated.titleType().name(), validated.titleName(),
                        validated.taxNo(), validated.registerAddress(), validated.registerPhone(),
                        validated.bankName(), validated.bankAccount(), makeDefault ? 1 : 0))
                        .compose(rs -> {
                            long newId = insertedId(rs);
                            return findTitleById(conn, tenantId, memberId, newId);
                        });
            }));
        });
    }

    @Override
    public Future<MemberInvoiceTitle> updateMemberTitle(
            MallScope scope, long titleId, SaveInvoiceTitleCommand command, long version) {
        return checked(() -> {
            long memberId = requireMemberId(scope);
            String tenantId = scope.tenantId();
            require(titleId > 0L, "titleId", "titleId must be positive");
            require(version >= 1L, "version", "version must be >= 1");
            ValidatedTitle validated = validateTitleCommand(command);

            return pool.withTransaction(conn -> findTitleByIdForUpdate(conn, tenantId, memberId, titleId)
                    .compose(existing -> {
                        if (existing == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.INVOICE_TITLE_NOT_FOUND, "titleId",
                                    "Invoice title not found: " + titleId));
                        }
                        if (existing.version() != version) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                    "Invoice title version conflict"));
                        }
                        boolean makeDefault = validated.isDefault();
                        Future<Void> clearFuture = makeDefault
                                ? clearDefaultTitle(conn, tenantId, memberId)
                                : Future.succeededFuture();
                        return clearFuture.compose(v -> query(conn, """
                                UPDATE mall_member_invoice_title
                                SET title_type = ?, title_name = ?, tax_no = ?,
                                    register_address = ?, register_phone = ?,
                                    bank_name = ?, bank_account = ?, is_default = ?,
                                    version = version + 1, updated_at = UTC_TIMESTAMP(3)
                                WHERE tenant_id = ? AND id = ? AND member_id = ? AND version = ? AND deleted_at IS NULL
                                """, validated.titleType().name(), validated.titleName(), validated.taxNo(),
                                validated.registerAddress(), validated.registerPhone(),
                                validated.bankName(), validated.bankAccount(), makeDefault ? 1 : 0,
                                tenantId, titleId, memberId, version))
                                .compose(rs -> {
                                    if (rs.rowCount() == 0) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                                "Invoice title version conflict"));
                                    }
                                    return findTitleById(conn, tenantId, memberId, titleId);
                                });
                    }));
        });
    }

    @Override
    public Future<Void> deleteMemberTitle(MallScope scope, long titleId) {
        return checked(() -> {
            long memberId = requireMemberId(scope);
            String tenantId = scope.tenantId();
            require(titleId > 0L, "titleId", "titleId must be positive");
            return pool.withTransaction(conn -> findTitleByIdForUpdate(conn, tenantId, memberId, titleId)
                    .compose(existing -> {
                        if (existing == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.INVOICE_TITLE_NOT_FOUND, "titleId",
                                    "Invoice title not found: " + titleId));
                        }
                        return query(conn, """
                                UPDATE mall_member_invoice_title
                                SET deleted_at = UTC_TIMESTAMP(3), is_default = 0,
                                    version = version + 1, updated_at = UTC_TIMESTAMP(3)
                                WHERE tenant_id = ? AND id = ? AND member_id = ? AND deleted_at IS NULL
                                """, tenantId, titleId, memberId).mapEmpty();
                    }));
        });
    }

    @Override
    public Future<MemberInvoiceTitle> setDefaultMemberTitle(MallScope scope, long titleId) {
        return checked(() -> {
            long memberId = requireMemberId(scope);
            String tenantId = scope.tenantId();
            require(titleId > 0L, "titleId", "titleId must be positive");
            return pool.withTransaction(conn -> findTitleByIdForUpdate(conn, tenantId, memberId, titleId)
                    .compose(existing -> {
                        if (existing == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.INVOICE_TITLE_NOT_FOUND, "titleId",
                                    "Invoice title not found: " + titleId));
                        }
                        return clearDefaultTitle(conn, tenantId, memberId)
                                .compose(v -> query(conn, """
                                        UPDATE mall_member_invoice_title
                                        SET is_default = 1, version = version + 1, updated_at = UTC_TIMESTAMP(3)
                                        WHERE tenant_id = ? AND id = ? AND member_id = ? AND deleted_at IS NULL
                                        """, tenantId, titleId, memberId))
                                .compose(v -> findTitleById(conn, tenantId, memberId, titleId));
                    }));
        });
    }

    @Override
    public Future<PageResult<InvoiceRequest>> listMemberInvoices(
            MallScope scope, InvoiceStatus status, String orderNo, int page, int pageSize) {
        return checked(() -> {
            long memberId = requireMemberId(scope);
            String tenantId = scope.tenantId();
            int safePage = Math.max(1, page);
            int safePageSize = Math.min(100, Math.max(1, pageSize));
            StringBuilder where = new StringBuilder(" WHERE tenant_id = ? AND member_id = ?");
            List<Object> params = new ArrayList<>();
            params.add(tenantId);
            params.add(memberId);
            if (status != null) {
                where.append(" AND status = ?");
                params.add(status.name());
            }
            if (orderNo != null && !orderNo.isBlank()) {
                where.append(" AND order_no = ?");
                params.add(orderNo.strip());
            }
            return pageQuery(where.toString(), params, safePage, safePageSize);
        });
    }

    @Override
    public Future<InvoiceRequest> applyInvoice(MallScope scope, ApplyInvoiceCommand command) {
        return checked(() -> {
            long memberId = requireMemberId(scope);
            String tenantId = scope.tenantId();
            require(command != null, "command", "request body is required");
            require(command.orderNo() != null && !command.orderNo().isBlank(), "orderNo", "orderNo is required");
            String orderNo = command.orderNo().strip();
            String buyerEmail = trimToNull(command.buyerEmail());
            if (command.amountCents() != null) {
                require(command.amountCents() > 0L, "amountCents", "amountCents must be positive");
            }

            return pool.withTransaction(conn -> orderRepository.lockOrderByNo(conn, tenantId, orderNo)
                    .compose(order -> {
                        if (order == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + orderNo));
                        }
                        if (order.memberId() != memberId) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + orderNo));
                        }
                        if (order.status() != OrderStatus.PAID
                                && order.status() != OrderStatus.SHIPPED
                                && order.status() != OrderStatus.PICKUP_PENDING_VERIFY
                                && order.status() != OrderStatus.COMPLETED) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_STATE_CONFLICT, "status",
                                    "Only PAID, SHIPPED, or COMPLETED orders can apply for an invoice"));
                        }
                        long invoicableCents = Math.max(0L, order.payableAmountCents() - order.refundedAmountCents());
                        if (invoicableCents <= 0L) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.INVOICE_AMOUNT_EXCEEDED, "amountCents",
                                    "Order has no remaining invoicable amount after refunds"));
                        }
                        long requestedCents = command.amountCents() != null
                                ? command.amountCents()
                                : invoicableCents;
                        if (requestedCents <= 0L || requestedCents > invoicableCents) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.INVOICE_AMOUNT_EXCEEDED, "amountCents",
                                    "Invoice amount " + requestedCents
                                            + " exceeds remaining invoicable amount " + invoicableCents));
                        }

                        return resolveTitleSnapshot(conn, tenantId, memberId, command)
                                .compose(title -> first(conn, """
                                        SELECT id FROM mall_invoice_request
                                        WHERE tenant_id = ? AND order_no = ?
                                          AND status IN ('PENDING', 'ISSUED', 'RED_FLUSH_REQUIRED')
                                        LIMIT 1 FOR UPDATE
                                        """, tenantId, orderNo).compose(existing -> {
                                    if (existing != null) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.INVOICE_ALREADY_EXISTS, "orderNo",
                                                "An active invoice already exists for order: " + orderNo));
                                    }
                                    String invoiceNo = idGenerator.nextId("INV");
                                    return query(conn, """
                                            INSERT INTO mall_invoice_request (
                                                tenant_id, invoice_no, order_id, order_no, member_id, merchant_id,
                                                title_type, title_name, tax_no, register_address, register_phone,
                                                bank_name, bank_account, buyer_email, amount_cents, status
                                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING')
                                            """, tenantId, invoiceNo, order.id(), order.orderNo(),
                                            memberId, order.merchantId(),
                                            title.titleType().name(), title.titleName(), title.taxNo(),
                                            title.registerAddress(), title.registerPhone(),
                                            title.bankName(), title.bankAccount(), buyerEmail, requestedCents)
                                            .compose(v -> findByNo(conn, tenantId, invoiceNo))
                                            .recover(err -> {
                                                if (duplicate(err)) {
                                                    return Future.failedFuture(new MallException(
                                                            MallErrorCode.INVOICE_ALREADY_EXISTS, "orderNo",
                                                            "An active invoice already exists for order: " + orderNo));
                                                }
                                                return Future.failedFuture(err);
                                            });
                                }));
                    }));
        });
    }

    @Override
    public Future<InvoiceRequest> getMemberOrderInvoice(MallScope scope, String orderNo) {
        return checked(() -> {
            long memberId = requireMemberId(scope);
            String tenantId = scope.tenantId();
            require(orderNo != null && !orderNo.isBlank(), "orderNo", "orderNo is required");
            return first(pool, "SELECT " + INVOICE_COLUMNS + """
                    FROM mall_invoice_request
                    WHERE tenant_id = ? AND order_no = ? AND member_id = ?
                    ORDER BY id DESC LIMIT 1
                    """, tenantId, orderNo.strip(), memberId).compose(row -> {
                if (row == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.INVOICE_NOT_FOUND, "orderNo",
                            "No invoice found for order: " + orderNo));
                }
                return Future.succeededFuture(mapInvoice(row));
            });
        });
    }

    @Override
    public Future<PageResult<InvoiceRequest>> listScopedInvoices(
            MallScope scope, InvoiceStatus status, Long merchantIdFilter, String orderNo, String invoiceNo,
            int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String tenantId = scope.tenantId();
            int safePage = Math.max(1, page);
            int safePageSize = Math.min(100, Math.max(1, pageSize));
            return merchantGuard.merchantFilter(scope, "merchant_id").compose(filter -> {
                StringBuilder where = new StringBuilder(" WHERE tenant_id = ?");
                List<Object> params = new ArrayList<>();
                params.add(tenantId);
                where.append(filter.sqlFragment());
                params.addAll(filter.params());
                if (filter.sqlFragment().isEmpty() && merchantIdFilter != null && merchantIdFilter > 0L) {
                    where.append(" AND merchant_id = ?");
                    params.add(merchantIdFilter);
                }
                if (status != null) {
                    where.append(" AND status = ?");
                    params.add(status.name());
                }
                if (orderNo != null && !orderNo.isBlank()) {
                    where.append(" AND order_no = ?");
                    params.add(orderNo.strip());
                }
                if (invoiceNo != null && !invoiceNo.isBlank()) {
                    where.append(" AND invoice_no = ?");
                    params.add(invoiceNo.strip());
                }
                return pageQuery(where.toString(), params, safePage, safePageSize);
            });
        });
    }

    @Override
    public Future<InvoiceRequest> getScopedInvoice(MallScope scope, String invoiceNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(invoiceNo != null && !invoiceNo.isBlank(), "invoiceNo", "invoiceNo is required");
            String tenantId = scope.tenantId();
            return merchantGuard.requireReadScope(scope).compose(resolved ->
                    findByNo(pool, tenantId, invoiceNo.strip()).compose(invoice -> {
                        if (invoice == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.INVOICE_NOT_FOUND, "invoiceNo",
                                    "Invoice not found: " + invoiceNo));
                        }
                        if (!resolved.platformGlobalRead()
                                && !Objects.equals(resolved.scopedMerchantId(), invoice.merchantId())) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId",
                                    "Invoice belongs to another merchant"));
                        }
                        return Future.succeededFuture(invoice);
                    }));
        });
    }

    @Override
    public Future<InvoiceRequest> issueInvoice(
            MallScope scope, String invoiceNo, IssueInvoiceRequestCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(invoiceNo != null && !invoiceNo.isBlank(), "invoiceNo", "invoiceNo is required");
            require(command != null, "command", "request body is required");
            String tenantId = scope.tenantId();
            String normNo = invoiceNo.strip();
            String requestedGw = trimToNull(command.gatewayCode());
            String gwKey = requestedGw == null
                    ? ElectronicInvoiceGateway.GATEWAY_MANUAL_UPLOAD
                    : requestedGw.toUpperCase(Locale.ROOT);
            ElectronicInvoiceGateway gateway = gateways.get(gwKey);
            if (gateway == null) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "gatewayCode",
                        "Unsupported electronic invoice gateway: " + gwKey));
            }

            return pool.withTransaction(conn -> findByNoForUpdate(conn, tenantId, normNo)
                    .compose(invoice -> {
                        if (invoice == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.INVOICE_NOT_FOUND, "invoiceNo", "Invoice not found: " + normNo));
                        }
                        return merchantGuard.assertWriteAllowed(scope, invoice.merchantId())
                                .compose(v -> checkExpectedVersion(invoice, command.expectedVersion()))
                                .compose(v -> {
                                    if (invoice.status() != InvoiceStatus.PENDING) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.INVOICE_STATE_CONFLICT, "status",
                                                "Only PENDING invoice can be issued, current: " + invoice.status()));
                                    }
                                    return orderRepository.lockOrderByNo(conn, tenantId, invoice.orderNo());
                                })
                                .compose(order -> {
                                    if (order == null) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.ORDER_NOT_FOUND, "orderNo",
                                                "Order not found: " + invoice.orderNo()));
                                    }
                                    long invoicable = Math.max(0L,
                                            order.payableAmountCents() - order.refundedAmountCents());
                                    if (invoice.amountCents() > invoicable) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.INVOICE_AMOUNT_EXCEEDED, "amountCents",
                                                "Order remaining invoicable amount (" + invoicable
                                                        + ") is less than invoice amount ("
                                                        + invoice.amountCents() + ")"));
                                    }
                                    return gateway.issueInvoice(new ElectronicInvoiceGateway.IssueInvoiceCommand(
                                            tenantId, invoice.invoiceNo(), invoice.orderNo(),
                                            invoice.merchantId(), invoice.titleType(), invoice.titleName(),
                                            invoice.taxNo(), invoice.amountCents(),
                                            command.pdfObjectKey(), command.pdfUrl(),
                                            command.invoiceCode(), command.invoiceNumber()));
                                })
                                .compose(issued -> query(conn, """
                                        UPDATE mall_invoice_request
                                        SET status = 'ISSUED',
                                            gateway_code = ?,
                                            gateway_serial_no = ?,
                                            invoice_code = ?,
                                            invoice_number = ?,
                                            pdf_object_key = ?,
                                            pdf_url = ?,
                                            operator_type = ?,
                                            operator_id = ?,
                                            issued_at = UTC_TIMESTAMP(3),
                                            version = version + 1,
                                            updated_at = UTC_TIMESTAMP(3)
                                        WHERE tenant_id = ? AND id = ? AND status = 'PENDING' AND version = ?
                                        """, issued.gatewayCode(), issued.gatewaySerialNo(),
                                        issued.invoiceCode(), issued.invoiceNumber(),
                                        issued.pdfObjectKey(), issued.pdfUrl(),
                                        operatorTypeOf(scope), scope.operatorId(),
                                        tenantId, invoice.id(), invoice.version()))
                                .compose(rs -> {
                                    if (rs.rowCount() == 0) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                                "Invoice modified concurrently"));
                                    }
                                    return findByNo(conn, tenantId, normNo);
                                });
                    }));
        });
    }

    @Override
    public Future<InvoiceRequest> redFlushInvoice(
            MallScope scope, String invoiceNo, RedFlushInvoiceRequestCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(invoiceNo != null && !invoiceNo.isBlank(), "invoiceNo", "invoiceNo is required");
            RedFlushInvoiceRequestCommand cmd = command != null
                    ? command
                    : new RedFlushInvoiceRequestCommand(null, null, null, null, null);
            String tenantId = scope.tenantId();
            String normNo = invoiceNo.strip();

            return pool.withTransaction(conn -> findByNoForUpdate(conn, tenantId, normNo)
                    .compose(invoice -> {
                        if (invoice == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.INVOICE_NOT_FOUND, "invoiceNo", "Invoice not found: " + normNo));
                        }
                        return merchantGuard.assertWriteAllowed(scope, invoice.merchantId())
                                .compose(v -> checkExpectedVersion(invoice, cmd.expectedVersion()))
                                .compose(v -> {
                                    if (invoice.status() != InvoiceStatus.ISSUED
                                            && invoice.status() != InvoiceStatus.RED_FLUSH_REQUIRED) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.INVOICE_STATE_CONFLICT, "status",
                                                "Only ISSUED or RED_FLUSH_REQUIRED invoice can be red-flushed, current: "
                                                        + invoice.status()));
                                    }
                                    String gwKey = invoice.gatewayCode() != null
                                            ? invoice.gatewayCode().toUpperCase(Locale.ROOT)
                                            : ElectronicInvoiceGateway.GATEWAY_MANUAL_UPLOAD;
                                    ElectronicInvoiceGateway gateway = gateways.getOrDefault(
                                            gwKey, gateways.get(ElectronicInvoiceGateway.GATEWAY_MANUAL_UPLOAD));
                                    return gateway.redFlushInvoice(
                                            new ElectronicInvoiceGateway.RedFlushInvoiceCommand(
                                                    tenantId, invoice.invoiceNo(), invoice.orderNo(),
                                                    invoice.merchantId(), invoice.amountCents(),
                                                    invoice.invoiceCode(), invoice.invoiceNumber(),
                                                    cmd.redInvoiceCode(), cmd.redInvoiceNumber(),
                                                    cmd.redPdfObjectKey(), cmd.redPdfUrl()));
                                })
                                .compose(red -> query(conn, """
                                        UPDATE mall_invoice_request
                                        SET status = 'RED_FLUSHED',
                                            red_invoice_code = ?,
                                            red_invoice_number = ?,
                                            red_pdf_object_key = ?,
                                            red_pdf_url = ?,
                                            operator_type = ?,
                                            operator_id = ?,
                                            red_flushed_at = UTC_TIMESTAMP(3),
                                            version = version + 1,
                                            updated_at = UTC_TIMESTAMP(3)
                                        WHERE tenant_id = ? AND id = ?
                                          AND status IN ('ISSUED', 'RED_FLUSH_REQUIRED') AND version = ?
                                        """, red.redInvoiceCode(), red.redInvoiceNumber(),
                                        red.redPdfObjectKey(), red.redPdfUrl(),
                                        operatorTypeOf(scope), scope.operatorId(),
                                        tenantId, invoice.id(), invoice.version()))
                                .compose(rs -> {
                                    if (rs.rowCount() == 0) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                                "Invoice modified concurrently"));
                                    }
                                    return findByNo(conn, tenantId, normNo);
                                });
                    }));
        });
    }

    @Override
    public Future<InvoiceRequest> rejectInvoice(
            MallScope scope, String invoiceNo, String reason, Long expectedVersion) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(invoiceNo != null && !invoiceNo.isBlank(), "invoiceNo", "invoiceNo is required");
            require(reason != null && !reason.isBlank(), "reason", "reject reason is required");
            String tenantId = scope.tenantId();
            String normNo = invoiceNo.strip();
            String normReason = reason.strip();

            return pool.withTransaction(conn -> findByNoForUpdate(conn, tenantId, normNo)
                    .compose(invoice -> {
                        if (invoice == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.INVOICE_NOT_FOUND, "invoiceNo", "Invoice not found: " + normNo));
                        }
                        return merchantGuard.assertWriteAllowed(scope, invoice.merchantId())
                                .compose(v -> checkExpectedVersion(invoice, expectedVersion))
                                .compose(v -> {
                                    if (invoice.status() != InvoiceStatus.PENDING) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.INVOICE_STATE_CONFLICT, "status",
                                                "Only PENDING invoice can be rejected, current: " + invoice.status()));
                                    }
                                    return query(conn, """
                                            UPDATE mall_invoice_request
                                            SET status = 'REJECTED',
                                                reject_reason = ?,
                                                operator_type = ?,
                                                operator_id = ?,
                                                rejected_at = UTC_TIMESTAMP(3),
                                                version = version + 1,
                                                updated_at = UTC_TIMESTAMP(3)
                                            WHERE tenant_id = ? AND id = ? AND status = 'PENDING' AND version = ?
                                            """, normReason, operatorTypeOf(scope), scope.operatorId(),
                                            tenantId, invoice.id(), invoice.version());
                                })
                                .compose(rs -> {
                                    if (rs.rowCount() == 0) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                                "Invoice modified concurrently"));
                                    }
                                    return findByNo(conn, tenantId, normNo);
                                });
                    }));
        });
    }

    /**
     * Marks an ISSUED invoice as RED_FLUSH_REQUIRED inside the caller's full-refund DB transaction
     * and publishes an outbox notification event to alert the invoice issuer.
     */
    public static Future<Void> markRedFlushRequiredOnFullRefund(
            SqlConnection conn, MallOutboxPort outboxPort, String tenantId, String orderNo) {
        if (conn == null || tenantId == null || orderNo == null || orderNo.isBlank()) {
            return Future.succeededFuture();
        }
        return first(conn, """
                SELECT id, invoice_no, merchant_id, amount_cents, title_name, invoice_number
                FROM mall_invoice_request
                WHERE tenant_id = ? AND order_no = ? AND status = 'ISSUED'
                LIMIT 1 FOR UPDATE
                """, tenantId, orderNo).compose(row -> {
            if (row == null) {
                return Future.succeededFuture();
            }
            long id = row.getLong("id");
            String invoiceNo = row.getString("invoice_no");
            long merchantId = row.getLong("merchant_id");
            long amountCents = row.getLong("amount_cents");
            String titleName = row.getString("title_name");
            String invoiceNumber = row.getString("invoice_number");
            return query(conn, """
                    UPDATE mall_invoice_request
                    SET status = 'RED_FLUSH_REQUIRED',
                        red_flush_required_at = UTC_TIMESTAMP(3),
                        version = version + 1,
                        updated_at = UTC_TIMESTAMP(3)
                    WHERE tenant_id = ? AND id = ? AND status = 'ISSUED'
                    """, tenantId, id).compose(rs -> {
                if (rs.rowCount() == 0 || outboxPort == null) {
                    return Future.succeededFuture();
                }
                String payloadJson = new JsonObject()
                        .put("tenantId", tenantId)
                        .put("invoiceNo", invoiceNo)
                        .put("orderNo", orderNo)
                        .put("merchantId", merchantId)
                        .put("amountCents", amountCents)
                        .put("titleName", titleName)
                        .put("invoiceNumber", invoiceNumber)
                        .encode();
                return outboxPort.publish(
                        conn,
                        InvoiceService.TOPIC_INVOICE_RED_FLUSH_REQUIRED,
                        "INVOICE_RED_FLUSH_REQUIRED:" + invoiceNo,
                        payloadJson,
                        Instant.now()).mapEmpty();
            });
        });
    }

    private Future<PageResult<InvoiceRequest>> pageQuery(
            String whereClause, List<Object> params, int page, int pageSize) {
        return first(pool, "SELECT COUNT(*) AS cnt FROM mall_invoice_request" + whereClause, params.toArray())
                .compose(cntRow -> {
                    long total = cntRow == null ? 0L : cntRow.getLong("cnt");
                    if (total == 0L) {
                        return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
                    }
                    int offset = (page - 1) * pageSize;
                    List<Object> listParams = new ArrayList<>(params.size() + 2);
                    listParams.addAll(params);
                    listParams.add(pageSize);
                    listParams.add(offset);
                    return query(pool, "SELECT " + INVOICE_COLUMNS + " FROM mall_invoice_request" + whereClause
                            + " ORDER BY id DESC LIMIT ? OFFSET ?", listParams.toArray())
                            .map(rs -> new PageResult<>(
                                    rows(rs, DefaultInvoiceService::mapInvoice), total, page, pageSize));
                });
    }

    private Future<ValidatedTitle> resolveTitleSnapshot(
            SqlConnection conn, String tenantId, long memberId, ApplyInvoiceCommand command) {
        if (command.titleId() != null && command.titleId() > 0L) {
            return findTitleById(conn, tenantId, memberId, command.titleId()).compose(title -> {
                if (title == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.INVOICE_TITLE_NOT_FOUND, "titleId",
                            "Invoice title not found: " + command.titleId()));
                }
                return Future.succeededFuture(new ValidatedTitle(
                        title.titleType(), title.titleName(), title.taxNo(),
                        title.registerAddress(), title.registerPhone(),
                        title.bankName(), title.bankAccount(), title.isDefault()));
            });
        }
        return Future.succeededFuture(validateTitleCommand(new SaveInvoiceTitleCommand(
                command.titleType(), command.titleName(), command.taxNo(),
                command.registerAddress(), command.registerPhone(),
                command.bankName(), command.bankAccount(), false)));
    }

    private static Future<Void> checkExpectedVersion(InvoiceRequest invoice, Long expectedVersion) {
        if (expectedVersion != null && invoice.version() != expectedVersion) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                    "Invoice version conflict: expected " + expectedVersion + ", actual " + invoice.version()));
        }
        return Future.succeededFuture();
    }

    private static ValidatedTitle validateTitleCommand(SaveInvoiceTitleCommand command) {
        require(command != null, "command", "title payload is required");
        require(command.titleType() != null, "titleType", "titleType is required");
        require(command.titleName() != null && !command.titleName().isBlank(),
                "titleName", "titleName is required");
        String titleName = command.titleName().strip();
        String taxNo = trimToNull(command.taxNo());
        if (command.titleType() == InvoiceTitleType.ENTERPRISE) {
            require(taxNo != null && !taxNo.isBlank(),
                    "taxNo", "taxNo is required for ENTERPRISE invoice title");
        }
        return new ValidatedTitle(
                command.titleType(),
                titleName,
                taxNo,
                trimToNull(command.registerAddress()),
                trimToNull(command.registerPhone()),
                trimToNull(command.bankName()),
                trimToNull(command.bankAccount()),
                command.isDefault());
    }

    private static long requireMemberId(MallScope scope) {
        require(scope != null, "scope", "scope is required");
        require(scope.operatorId() != null && scope.operatorId() > 0L, "memberId", "memberId must be positive");
        return scope.operatorId();
    }

    private static String operatorTypeOf(MallScope scope) {
        if (scope.isAdminPlatform()) {
            return "ADMIN";
        }
        return scope.merchantId() != null ? "MERCHANT" : "SYSTEM";
    }

    private static Future<Void> clearDefaultTitle(SqlConnection conn, String tenantId, long memberId) {
        return query(conn, """
                UPDATE mall_member_invoice_title
                SET is_default = 0, updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND member_id = ? AND is_default = 1 AND deleted_at IS NULL
                """, tenantId, memberId).mapEmpty();
    }

    private static Future<MemberInvoiceTitle> findTitleById(
            io.vertx.sqlclient.SqlClient client, String tenantId, long memberId, long titleId) {
        return first(client, "SELECT " + TITLE_COLUMNS + """
                FROM mall_member_invoice_title
                WHERE tenant_id = ? AND id = ? AND member_id = ? AND deleted_at IS NULL
                """, tenantId, titleId, memberId).map(row -> row == null ? null : mapTitle(row));
    }

    private static Future<MemberInvoiceTitle> findTitleByIdForUpdate(
            SqlConnection conn, String tenantId, long memberId, long titleId) {
        return first(conn, "SELECT " + TITLE_COLUMNS + """
                FROM mall_member_invoice_title
                WHERE tenant_id = ? AND id = ? AND member_id = ? AND deleted_at IS NULL
                FOR UPDATE
                """, tenantId, titleId, memberId).map(row -> row == null ? null : mapTitle(row));
    }

    private static Future<InvoiceRequest> findByNo(
            io.vertx.sqlclient.SqlClient client, String tenantId, String invoiceNo) {
        return first(client, "SELECT " + INVOICE_COLUMNS + """
                FROM mall_invoice_request
                WHERE tenant_id = ? AND invoice_no = ?
                """, tenantId, invoiceNo).map(row -> row == null ? null : mapInvoice(row));
    }

    private static Future<InvoiceRequest> findByNoForUpdate(
            SqlConnection conn, String tenantId, String invoiceNo) {
        return first(conn, "SELECT " + INVOICE_COLUMNS + """
                FROM mall_invoice_request
                WHERE tenant_id = ? AND invoice_no = ?
                FOR UPDATE
                """, tenantId, invoiceNo).map(row -> row == null ? null : mapInvoice(row));
    }

    private static MemberInvoiceTitle mapTitle(Row row) {
        return new MemberInvoiceTitle(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("member_id"),
                InvoiceTitleType.valueOf(row.getString("title_type")),
                row.getString("title_name"),
                row.getString("tax_no"),
                row.getString("register_address"),
                row.getString("register_phone"),
                row.getString("bank_name"),
                row.getString("bank_account"),
                row.getInteger("is_default") != null && row.getInteger("is_default") == 1,
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static InvoiceRequest mapInvoice(Row row) {
        return new InvoiceRequest(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("invoice_no"),
                row.getLong("order_id"),
                row.getString("order_no"),
                row.getLong("member_id"),
                row.getLong("merchant_id"),
                InvoiceTitleType.valueOf(row.getString("title_type")),
                row.getString("title_name"),
                row.getString("tax_no"),
                row.getString("register_address"),
                row.getString("register_phone"),
                row.getString("bank_name"),
                row.getString("bank_account"),
                row.getString("buyer_email"),
                row.getLong("amount_cents"),
                InvoiceStatus.valueOf(row.getString("status")),
                row.getString("pdf_object_key"),
                row.getString("pdf_url"),
                row.getString("invoice_code"),
                row.getString("invoice_number"),
                row.getString("red_invoice_code"),
                row.getString("red_invoice_number"),
                row.getString("red_pdf_object_key"),
                row.getString("red_pdf_url"),
                row.getString("gateway_code"),
                row.getString("gateway_serial_no"),
                row.getString("reject_reason"),
                row.getString("operator_type"),
                row.getLong("operator_id"),
                instant(row, "issued_at"),
                instant(row, "red_flush_required_at"),
                instant(row, "red_flushed_at"),
                instant(row, "rejected_at"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }

    private record ValidatedTitle(
            InvoiceTitleType titleType,
            String titleName,
            String taxNo,
            String registerAddress,
            String registerPhone,
            String bankName,
            String bankAccount,
            boolean isDefault) {
    }
}
