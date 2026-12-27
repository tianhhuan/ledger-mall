# LedgerMall 部署运维手册（B2C / B2B2C 双路径）

配套文档：`deploy/pickup.md`（门店自提与核销）、`deploy/reconcile.md`（账本与渠道对账）、`README.md`（快速启动）。本文约定命令均可复跑；涉及密钥一律通过环境变量或只读文件挂载，不写入数据库、不打入镜像、不出现在日志与提交中。

## 1. 依赖、开关与权限参考

### 1.1 必需依赖

| 依赖 | 版本 | 说明 |
| --- | --- | --- |
| MySQL | 8.4 | 事务存储；迁移经 `scripts/mall-migrate.sh --path b2c|b2b2c`（模块清单 `DB_MIGRATION_MODULES`） |
| Redis | 7.4 | 会话令牌、限流、分布式锁、秒杀库存；URL `REDIS_URL`，键前缀 `REDIS_KEY_PREFIX`（两路径不得共用同一 DB+前缀） |
| JDK | 21 | FatJAR 运行时 |

### 1.2 可选依赖（未配置时的降级行为）

| 依赖 | 开关/变量 | 默认 | 未启用时 |
| --- | --- | --- | --- |
| S3 对象存储 | `APP_MODULE_MALL_S3_*` | 指向本地 MinIO | 媒体库不可用，其余交易功能正常 |
| Meilisearch 检索 | `SEARCH_ENGINE=MEILISEARCH` | `MYSQL` | 使用 MySQL 全文检索回退 |
| 物流追踪商 | `APP_MODULE_MALL_LOGISTICS_*` | 空 | 下单/发货可用，仅无承运商轨迹查询 |
| 支付渠道（微信 V3 / 支付宝） | `APP_MODULE_MALL_WECHAT_*` / `ALIPAY_*`（PEM 只读挂载 `*_PATH`） | 空 | 渠道不出现；`MOCK_GATEWAY` 仅限测试环境，生产严禁开启 |
| 邮件/SMS/Webhook 通知 | Admin 通知渠道配置（密钥经服务端解析，不落库不回传） | 站内信 | 站内信始终可用 |
| 微信履约上报 | `WechatShippingClient` 相关配置 | 空 | 普通发货流程不受影响 |

### 1.3 行为开关（默认值与启用前置）

| 开关 | 默认 | 说明与启用前置 |
| --- | --- | --- |
| `APP_MODULE_MALL_PAYMENT_COMPENSATE_ENABLED` | `true` | 超时/迟到回调与失败团退款的补偿巡检；生产保持开启 |
| `APP_MODULE_MALL_OPS_RECONCILE_ENABLED` | `true` | 账本巡检（`mall_ops_reconcile_log`）；配合 `deploy/reconcile.md` |
| `APP_MODULE_MALL_B2B2C_AUTO_SETTLE_ENABLED` | `false` | B2B2C 周期自动结算；默认手工生成结算单 |
| 门店自提总开关 | `false` | Admin `/pickup` 或 `PUT /mall/admin/pickup/settings`；启用前置见 `deploy/pickup.md`（迁移至 `mall-core:V049`、门店/人员/权限就绪） |
| 拼团买家入口 | 活动级 `buyerEntryEnabled` | 按活动开启；拼团/秒杀不与自提叠加（服务端强约束） |
| Mock 支付 | Storefront 构建 `VITE_ENABLE_MOCK_PAY` | 生产必须 `false`；仅测试 E2E 构建开启 |
| Outbox | `OUTBOX_POLL_INTERVAL_MS=1000` 等 | 延时关单/自动确认/自动评价/分佣解冻/搜索同步等经 Outbox 执行 |

### 1.4 权限要点

- Admin 侧菜单/按钮由权限位驱动（`mall:pickup:read|write|verify`、`mall:merchant:write` 等）；商户侧操作员经 Merchant 后台管理，核销人员须绑定有效操作员账号（`deploy/pickup.md` 第 1–2 步）。
- B2B2C 商户资金操作（结算确认、提现）默认 OWNER/FINANCE 角色；跨商户访问一律 403（见 `MallPhaseI2RealDbTest` 等集成回归）。

## 2. 双路径部署与升级

### 2.1 首次部署

1. 准备 `.env`（`deploy/b2c.env.example` 或 `deploy/b2b2c.env.example`），替换全部 `CHANGE_ME_*`；JWT 密钥 ≥32 字节且互不相同，`APP_MODULE_MALL_MERCHANT_CRYPTO_KEY` 为 Base64 32 字节 AES-GCM 密钥。
2. 迁移（先备份，见 2.3）：
   ```bash
   set -a && source .env && set +a
   ./scripts/mall-migrate.sh --path b2c     # Path B 为 --path b2b2c
   ```
3. 启动：
   ```bash
   docker compose --profile b2c up -d       # Path B 为 --profile b2b2c
   # 或裸机：mvn -f backend/pom.xml package -DskipTests 后运行对应 fat-jar
   ```
4. 健康检查（存活/就绪分离）：
   ```bash
   curl -fsS http://127.0.0.1:8080/health/live    # Path B: 8081
   curl -fsS http://127.0.0.1:8080/health/ready
   curl -fsSI https://<域名>/           # Storefront；/admin/、/merchant/（仅 Path B）
   ```

### 2.2 升级

1. 备份（见 2.3）→ 发布停写窗口（可选）：暂停支付回调与核销写入。
2. 部署新 fat-jar/镜像 → 执行迁移（只前滚，历史迁移文件不可改）→ 健康检查 → 按第 4 节冒烟。
3. B2C 与 B2B2C 各自独立迁移与启动，可分别升级；`mall-core` 模块迁移为两者公共部分。

### 2.3 备份与恢复

```bash
# 备份（业务库全量 + 账本一致点）
mysqldump --single-transaction --set-gtid-purged=OFF -h <host> -u <user> -p <db> > backup-$(date +%F).sql
# Redis 仅承载可重建状态（限流/库存缓存/会话），不作为资金依据；如需可复制 RDB。
```

恢复：停应用 → 导入备份 → **重放备份点之后的迁移不可行时，回滚应用镜像至备份时版本** → 健康检查 → `reconcile-now` 校验 `balanced=true` → 再恢复对外。对象存储（S3）与数据库分别备份；媒体恢复后用 `reconcile` 无需处理（媒体不参与账本）。

### 2.4 回滚

- 应用回滚 = 回退镜像/fat-jar 版本；**迁移不支持自动降级**，回滚到含新迁移版本之前的镜像前必须恢复对应备份。
- 逻辑回滚（配置类）：通过 Admin 开关（自提总开关、商户状态、渠道启停）即时生效，无需回滚版本。

## 3. 小程序发布（四端构建之一）

```bash
cd frontend && npm run build:all        # admin / merchant / storefront / miniapp(mp-weixin)
```

产物：`frontend/apps/miniapp/dist/build/mp-weixin`。上传发布需在微信开发者工具使用已授权的测试/正式 AppID；**当前微信开发者工具冒烟与真机验证未执行，待验清单见 #48**（无 AppID 时 IDE 拒绝导入，`APPID_ERROR`）。构建 API 地址默认 `127.0.0.1:8080`，其他环境构建前设置 `VITE_API_BASE_URL`；不得连接生产交易环境。

## 4. 冒烟与 CI/E2E 复跑

```bash
# FatJar 冒烟（迁移→启动→健康检查→模块注册→reconcile balanced→优雅关闭）
./scripts/smoke-fatjar.sh --path all            # 或 --path b2c / b2b2c

# 双路径全栈 E2E（临时库 + Redis DB 15 + 随机端口，结束自动清理）
set -a && source .env.it && set +a              # 参考 .env.it.example
MYSQL_POOL_SIZE=2 ./scripts/e2e-full-stack.sh --path all
```

CI：`.github/workflows/ci.yml` 六项检查（Contract、Backend Unit、Frontend Quality、Backend RealDb、**Full-Stack E2E (B2C)**、**Full-Stack E2E (B2B2C)**）对 PR 与主干推送自动运行；复跑 `gh run rerun <run-id> --failed` 或 `gh workflow run ci.yml`。失败诊断：e2e job 上传 `e2e-<path>-failure-logs` artifact。

## 5. 故障排查流程

| 场景 | 排查步骤 |
| --- | --- |
| 支付回调超时/迟到/重复 | `mall_pay_order` 状态与幂等键核对 → `POST /mall/admin/payment-compensate-now`（幂等）→ 渠道账单对账（`deploy/reconcile.md` 第 1.2 步） |
| 失败团退款 | 团状态/参与者状态核对 → 补偿任务自动退款；渠道退款超时转 REFUNDING 由补偿收敛，FAILED 后可用 `POST /mall/admin/after-sales/{no}/retry-refund` |
| 核销阻塞 | 见 `deploy/pickup.md`（售后在途阻断、全额退款拒核销、人员/门店停用、限流 429） |
| Outbox 积压/失败 | `GET /mall/admin/ops/outbox-events` 查看 `status/retry_count` → `POST .../outbox-events/{id}/retry` 或 `batch-retry`；通知类失败另查通知投递运维视图 |
| 账本差异 | `POST /mall/admin/ops/reconcile-now` → 按 `deploy/reconcile.md` 第 2 节定位；禁止直接改余额 |

## 6. 已验证范围与限制

- 本文部署、迁移、健康检查、冒烟与 E2E 命令均在隔离环境（临时 MySQL 8.4 / Redis 7.4 容器）对两条路径实测通过（见 #49 验收记录）。
- 微信开发者工具 IDE 冒烟、真机与真实支付渠道验证**未执行**，待验清单与补验步骤见 #48；未开通正式渠道不影响上述工程验证的有效范围。
