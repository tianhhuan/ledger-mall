# 商户结算与账本对账手册（B2C / B2B2C）

金额全部为整数分（cents）。对账口径：账本借贷平衡（`balanced=true`）+ 按业务单关联的逐笔金额一致。自动对账不修改任何余额；发现差异时按本文定位业务单与分录，禁止直接改余额修正结果。

## 1. 可复跑对账步骤

1. 触发平台对账（Redis 分布式锁互斥，写入 `mall_ops_reconcile_log` 审计）：

   ```bash
   curl -sS -X POST -H "Authorization: Bearer $ADMIN_TOKEN" \
     https://<admin-host>/api/v1/mall/admin/ops/reconcile-now
   # 期望：{"balanced": true, ...}
   curl -sS -H "Authorization: Bearer $ADMIN_TOKEN" \
     "https://<admin-host>/api/v1/mall/admin/ops/reconcile-logs?page=1&pageSize=10"
   ```

   `balanced=false` 时，响应中的 trial balance / account mismatch 明细给出不平衡的账本与账户，按第 2 节定位。
2. 渠道账单对账（T+1，覆盖渠道手续费）：

   ```bash
   curl -sS -X POST -H "Authorization: Bearer $ADMIN_TOKEN" \
     -H 'Content-Type: application/json' \
     -d '{"channelCode":"ALIPAY","billDate":"<yyyy-MM-dd>"}' \
     https://<admin-host>/api/v1/mall/admin/channel-bills/reconcile
   ```

   差异行按 `pay_order_no`/`refund_request_no` 与本地 `mall_pay_order`、`mall_refund_request` 逐笔核对。
3. 商户应结款核对（B2B2C）：
   - 账本口径：`MALL:MERCHANT_SETTLEMENT_PAYABLE:<merchantId>` 账户余额应等于
     `Σ 已完成子订单应付 − Σ 售后冲回（退款 − 冲回佣金）`，与最新结算单
     `ledgerBalanceSnapshotCents` 一致。
   - 结算单口径：`GET /api/v1/mall/admin/settlements?merchantId=...` 核对
     `grossOrderAmountCents`、`commissionCents`、`refundClawbackCents`、`netSettlementCents`。
   - 提现后核对 `MALL:MERCHANT_WITHDRAWAL_FROZEN:<merchantId>` 与 `mall_merchant_withdrawal` 状态。
4. 支付单 ↔ 子订单 ↔ 售后单关联查询（脱敏，可复跑）：

   ```sql
   SELECT p.pay_order_no, p.order_type, p.pay_amount_cents, p.refunded_amount_cents,
          o.order_no, o.fulfillment_type, o.status, o.refunded_amount_cents,
          a.after_sale_no, a.status,
          a.refund_buyer_cents, a.refund_platform_promo_cents, a.refund_merchant_promo_cents,
          a.refund_commission_cents, a.order_settled_snapshot
   FROM mall_pay_order p
   JOIN mall_order o ON o.pay_order_no = p.pay_order_no AND o.tenant_id = p.tenant_id
   LEFT JOIN mall_after_sale a ON a.order_no = o.order_no AND a.tenant_id = o.tenant_id
   WHERE p.tenant_id = 'default' AND p.created_at >= ? AND p.created_at < ?;
   ```

   期望：每个支付单 `Σ o.refunded_amount_cents ≤ p.pay_amount_cents`；每个售后单
   实退 `refund_buyer_cents + refund_platform_promo_cents + refund_merchant_promo_cents`
   与佣金冲回 `refund_commission_cents` 之和等于应付账户变动净额；
   `order_settled_snapshot=1` 表示退款发生在该单已结算之后（已结算冲回）。
5. 账本分录抽查：`sys_outbox_event.biz_key` 与 `ledger_tx` 的业务关联键关联支付单号、
   售后单号、结算单号、提现单号，核对每笔 `ledger_entry` 借贷方向与金额。

## 2. 差异定位流程

1. `reconcile-now` 返回不平衡的 `account_code`：先用 `ledger_account` 与该账户全部
   `ledger_entry` 求和，确认账本内部平衡（账本恒平衡时差异一定来自业务口径）。
2. 按账户段定位业务域：
   - `MALL:PLATFORM_ESCROW_PAYABLE:<merchantId>`：已付未完成订单（含自提待核销）；
   - `MALL:MERCHANT_SETTLEMENT_PAYABLE:<merchantId>`：完成后应结款，售后冲回同步减少；
   - `MALL:PLATFORM_COMMISSION_REVENUE:1`：完成分佣，售后按比例冲回；
   - `MALL:PLATFORM_REFUND_PAYABLE:1`：渠道退款在途（退款回调未到）；
   - `MALL:PLATFORM_CASH_CLEARING:1`：渠道收款在途（支付回调未到）。
3. 在途差异先跑补偿任务 `POST /api/v1/mall/admin/payment-compensate-now`（超时退款重试、
   过期团退款、迟到回调收敛），再重新对账；补偿任务幂等，重跑不重复退款或入账。
4. 仍不一致时导出差异账单（脱敏后）人工核对，修复路径只允许新增更正分录或按售后/补偿
   流程重放，不得直接 UPDATE 余额。

## 3. 脱敏差异示例

```text
时间：2026-12-27 03:20 (UTC+8)   运行：reconcile-now #1042   结果：balanced=false
unbalanced_trial_balance:
  account: MALL:PLATFORM_ESCROW_PAYABLE:8821   方向差: -4000
account_mismatch:
  account: MALL:PLATFORM_ESCROW_PAYABLE:8821
  ledger_entries_sum: 690000
  ledger_account_balance: 686000
  diff: -4000
关联定位：
  近 1 小时 refund_after_sale: AS-20261227-xxxx（order O-xxxx，实退 4000 分）
  分录：credit BUYER_BALANCE 4000 / debit PLATFORM_ESCROW_PAYABLE 4000
  但 ledger_account 余额未随 entries 更新 -> 判定为账本账户余额刷新延迟，重跑补偿任务后恢复一致。
```

常见差异成因对照：

| 现象 | 常见成因 | 处理 |
|---|---|---|
| `PLATFORM_CASH_CLEARING` 与渠道金额差异 | 支付回调迟到/丢失 | 补偿任务重放；渠道账单对账补单 |
| `PLATFORM_REFUND_PAYABLE` 长期非零 | 渠道退款超时/拒绝 | `retry-refund` 或 `payment-compensate-now` |
| 应结款与结算单不符 | 期间边界（退款发生在期末后） | 退款冲回实时入账，重生成下一期结算单核对 |
| 失败团订单未计入应结 | 设计如此：失败团不计应结，只退款 | 核对 `mall_group_buy_group` 状态与退款流水 |

## 4. 回归与样例

固定整数分样例（成员充值 200000；订单 6000+4000=10000；自提 3000；800 bps 佣金）已固化为
`MallPhaseJ5FundConsistencyRealDbTest`：跨日部分退款（期末后退款 → 冲回 320 + 应结减少 3680）
与自提核销后全额退款（冲回 240 + 应结减少 2760），每阶段断言 ESCROW/COMMISSION/PAYABLE/
BUYER_BALANCE 精确值并调用 `reconcile-now` 断言 `balanced=true`。失败团退款见
`MallPhaseH2RealDbTest`，自提核销前退款竞态见 `MallPhaseI2RealDbTest`，渠道退款超时/重试与
重复/迟到回调见 `MallPhaseH2RealDbTest` 与 `MallTradeLedgerOutboxRealDbTest`。
