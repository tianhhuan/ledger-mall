package io.ledgermall.core.spi;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;

/**
 * SPI isolating mall-core checkout/refund points deduction from Path A loyalty storage.
 * Path B deployments bind {@link #NOOP} so mall_b2c_* tables are never touched.
 */
public interface PointsDeductionPort {

    PointsDeductionPort NOOP = new PointsDeductionPort() {
        @Override
        public Future<Long> previewDeduction(SqlClient client, MallScope scope, long memberId,
                                             long requestedPoints, long maxDeductibleCents) {
            if (requestedPoints > 0L) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "pointsToUse",
                        "Points deduction is only supported in B2C mode"));
            }
            return Future.succeededFuture(0L);
        }

        @Override
        public Future<Void> deductInOrderTx(SqlConnection conn, MallScope scope, long memberId,
                                            String payOrderNo, long pointsToDeduct) {
            if (pointsToDeduct > 0L) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.INVALID_ARGUMENT, "pointsToUse",
                        "Points deduction is only supported in B2C mode"));
            }
            return Future.succeededFuture();
        }

        @Override
        public Future<Void> refundInOrderTx(SqlConnection conn, MallScope scope, long memberId,
                                            String payOrderNo, long pointsToRefund, String reason) {
            return Future.succeededFuture();
        }
    };

    Future<Long> previewDeduction(SqlClient client, MallScope scope, long memberId,
                                  long requestedPoints, long maxDeductibleCents);

    Future<Void> deductInOrderTx(SqlConnection conn, MallScope scope, long memberId,
                                 String payOrderNo, long pointsToDeduct);

    Future<Void> refundInOrderTx(SqlConnection conn, MallScope scope, long memberId,
                                 String payOrderNo, long pointsToRefund, String reason);
}
