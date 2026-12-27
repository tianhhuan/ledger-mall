# LedgerMall

基于 `ledger-gate` 底座构建的纯异步非阻塞电商交易与账务系统（Java 21 + Eclipse Vert.x + MySQL 8.4 + Redis 7.4 + S3 对象存储 + Vue 3 / TypeScript）。

---

## 1. 架构总览

- **后端（`backend/`）**：
  - 零 ORM / 零 JDBC / 零 Flyway / 零 `ThreadLocal`，全链路基于 Vert.x Reactive 异步非阻塞模型。
  - 所有金额使用 **整数分（`BIGINT`）**，所有时间字段使用 **UTC `DATETIME(3)`**。
  - 契约先行（Contract-First）：OpenAPI 3.0 契约收敛在 `contracts/`，前端类型与客户端由契约自动生成。
  - 核心模块：
    - `mall-core`：商品/类目/品牌/SKU、购物车、订单与逆向售后、优惠券/秒杀/分销、支付与账本对账、S3 对象存储与物流追踪。
    - `mall-payment-channels`：微信支付 V3 / 支付宝渠道协议适配与回调验签。
    - `mall-extension`：商城公共 HTTP 路由、会员 JWT 鉴权与定时任务/Outbox 调度。
    - `mall-b2c` / `mall-b2b2c`：双路径业务实现。
    - `mall-app-b2c` / `mall-app-b2b2c`：双路径独立 FatJAR 启动入口。
- **前端（`frontend/`）**：
  - Monorepo 工作区（npm workspaces）：
    - `packages/mall-api`：基于 OpenAPI 生成的强类型客户端。
    - `packages/mall-ui`：三端共享 UI 组件与工具。
    - `apps/storefront`：C 端商城前台（部署路径 `/`）。
    - `apps/admin`：平台运营管理后台（部署路径 `/admin/`）。
    - `apps/merchant`：B2B2C 商户工作台（部署路径 `/merchant/`）。
- **基础设施**：
  - **MySQL 8.4**：事务存储与幂等/账本状态机（通过 `scripts/mall-migrate.sh` 执行版本化 SQL 迁移）。
  - **Redis 7.4**：会话令牌、限流、分布式锁、秒杀库存与物流缓存。
  - **MinIO / S3 兼容存储**：商品图片、售后凭证等对象存储。
  - **Nginx 1.27**：三端静态资源路由与 `/api/`、`/health/` 反向代理。

---

## 2. 双路径差异说明（Path A vs Path B）

| 维度 | Path A：`mall-app-b2c`（自营单店） | Path B：`mall-app-b2b2c`（多商户平台） |
| --- | --- | --- |
| 启动模块 | `backend/mall-app-b2c`（默认端口 `8080`） | `backend/mall-app-b2b2c`（默认端口 `8081`） |
| 数据库迁移模块 | `DB_MIGRATION_MODULES=mall-core,mall-b2c` | `DB_MIGRATION_MODULES=mall-core,mall-b2b2c` |
| 鉴权域（JWT Realm） | 双域：Admin（`APP_JWT_SECRET`）+ Member（`APP_MODULE_MALL_JWT_SECRET`） | 三域：Admin + Member + Merchant（`APP_MODULE_MALL_MERCHANT_JWT_SECRET`） |
| 商户侧能力 | 无（不启用 `/merchant/` 与商户表） | 商户入驻/审核、子订单拆分、佣金结算、T+N 提现与企业打款（AES-GCM 银行卡加密） |
| 前端产物 | Storefront（`/`）+ Admin（`/admin/`） | Storefront（`/`）+ Admin（`/admin/`）+ Merchant（`/merchant/`） |
| Compose Profile | `--profile b2c` | `--profile b2b2c` |

---

## 3. 10 分钟快速启动

### 方式一：Docker Compose 一键编排（推荐）

> 前置条件：Docker 24+（含 Docker Compose v2+），且宿主机本地 Maven 仓库（默认 `~/.m2/repository`）已安装 `io.adminplatform`（`ledger-gate`）构件。

1. **准备环境变量文件 `.env`**（以 Path B `b2b2c` 为例；Path A 请改用 `deploy/b2c.env.example`）：
   ```bash
   cp deploy/b2b2c.env.example .env
   ```
   编辑 `.env`，至少替换以下占位符（`BOOTSTRAP_ADMIN_PASSWORD_HASH` 需为单引号包裹的 BCrypt 哈希，且各 JWT 密钥 >= 32 字节并互不相同）：
   - `MYSQL_ROOT_PASSWORD`、`MYSQL_PASSWORD`、`REDIS_PASSWORD`
   - `MINIO_ROOT_USER`、`MINIO_ROOT_PASSWORD`（及对应的 `APP_MODULE_MALL_S3_ACCESS_KEY` / `APP_MODULE_MALL_S3_SECRET_KEY`）
   - `BOOTSTRAP_ADMIN_PASSWORD_HASH`
   - `APP_JWT_SECRET`、`APP_MODULE_MALL_JWT_SECRET`、`APP_MODULE_MALL_MERCHANT_JWT_SECRET`、`APP_MODULE_MALL_MERCHANT_CRYPTO_KEY`、`APP_MODULE_MALL_PAYMENT_SECRET`

2. **启动全栈服务**：
   ```bash
   # Path B (B2B2C 多商户)
   docker compose --profile b2b2c up -d

   # 或 Path A (B2C 自营)
   docker compose --profile b2c up -d
   ```

3. **验证服务健康状态与三端入口**（若设置了 `NGINX_PORT=18080` 请替换对应端口）：
   ```bash
   curl -fsS http://127.0.0.1:8081/health/live   # Path A 为 8080
   curl -fsS http://127.0.0.1:8081/health/ready
   curl -fsSI http://127.0.0.1/                   # Storefront
   curl -fsSI http://127.0.0.1/admin/             # Admin
   curl -fsSI http://127.0.0.1/merchant/          # Merchant (Path B)
   ```

4. **单独构建容器镜像**：
   ```bash
   # 后端 Path A (B2C)
   docker build -f backend/Dockerfile --build-arg APP_MODULE=mall-app-b2c --build-context m2="${HOME}/.m2/repository" -t ledger-mall-backend-b2c:latest backend

   # 后端 Path B (B2B2C)
   docker build -f backend/Dockerfile --build-arg APP_MODULE=mall-app-b2b2c --build-context m2="${HOME}/.m2/repository" -t ledger-mall-backend-b2b2c:latest backend

   # 前端 Nginx 三端合一镜像
   docker build -f frontend/Dockerfile -t ledger-mall-frontend:latest .
   ```

5. **停止并清理**：
   ```bash
   docker compose --profile b2b2c down -v
   ```

---

### 方式二：本地开发与测试

> 前置条件：JDK 21、Maven 3.9+、Node.js 22+、MySQL 8.4、Redis 7.4。

1. **契约校验与前端 SDK 生成**：
   ```bash
   ./scripts/mall-openapi.sh && ./scripts/gen-frontend-api.sh
   ```

2. **执行数据库迁移**：
   ```bash
   set -a && source .env && set +a
   ./scripts/mall-migrate.sh --path b2b2c   # 或 --path b2c
   ```

3. **后端构建与测试**：
   ```bash
   # 编译并打包 FatJAR
   mvn -f backend/pom.xml package -DskipTests

   # 运行单元测试
   mvn -f backend/pom.xml test

   # 运行 RealDb 集成测试（串行 + MYSQL_POOL_SIZE=2，运行前请清场测试用 Redis DB 15）
   MYSQL_POOL_SIZE=2 mvn -f backend/pom.xml -pl mall-itests test -Dtest='*RealDbTest'
   ```

4. **前端开发、单测与构建**：
   ```bash
   cd frontend
   npm ci
   npm test
   npm run build

   # 本地启动三端 Vite 开发服务器（按需）
   npm run dev:storefront
   npm run dev:admin
   npm run dev:merchant
   ```

5. **全栈冒烟与 E2E 验证**：
   ```bash
   ./scripts/smoke-fatjar.sh --path all
   ./scripts/e2e-full-stack.sh --path all
   ```

---

## 3.5 运维与部署文档

- `deploy/ops.md`：依赖/开关/权限参考、双路径部署升级、备份恢复与回滚、小程序发布、CI/E2E 复跑、故障排查流程。
- `deploy/reconcile.md`：账本对账步骤、差异定位流程与脱敏差异示例。
- `deploy/pickup.md`：门店自提与核销（含小程序开发者工具冒烟步骤）。
- `deploy/b2c.env.example` / `deploy/b2b2c.env.example`：两路径环境变量模板（含全部可选依赖占位与默认值）。
- CI（`.github/workflows/ci.yml`）：契约、后端单测、前端质量、RealDb 集成与 B2C/B2B2C 双路径全栈 E2E 六项检查，对 PR 与主干推送自动运行。

## 3.6 前端四端构建

```bash
cd frontend && npm run build:all    # admin + merchant + storefront + miniapp(mp-weixin)
```

小程序产物 `frontend/apps/miniapp/dist/build/mp-weixin`；发布与 IDE 冒烟步骤见 `deploy/ops.md` 第 3 节，真机与真实渠道验收待验清单见 #48。

---

## 4. 生产部署检查清单

- [ ] **密钥与域隔离**：`APP_JWT_SECRET`、`APP_MODULE_MALL_JWT_SECRET`、`APP_MODULE_MALL_MERCHANT_JWT_SECRET` 均不少于 32 字节且**严禁相同**；`APP_MODULE_MALL_MERCHANT_CRYPTO_KEY` 使用独立的 32 字节 Base64 AES-GCM 密钥。
- [ ] **初始管理员哈希**：在首次执行数据库迁移（`V002`）前设置高强度 `BOOTSTRAP_ADMIN_PASSWORD_HASH`，迁移完成后可从运行环境移除或轮换。
- [ ] **禁止 Mock 支付**：生产构建 Storefront 必须保持 `VITE_ENABLE_MOCK_PAY=false`，严禁向前端注入任何支付签名密钥。
- [ ] **支付渠道凭证**：微信 Pay V3 与支付宝私钥/证书通过只读挂载文件（`*_PATH`）传入容器，严禁写入数据库或打入镜像。
- [ ] **传输与数据库安全**：Nginx 层启用 HTTPS/TLS 1.2+ 与 HSTS；MySQL 启用 `MYSQL_SSL_MODE=REQUIRED` 或 `VERIFY_IDENTITY`；Redis 启用密码鉴权与内网隔离。
- [ ] **对象存储与缓存**：生产环境建议对接托管 S3/OSS（配置 `APP_MODULE_MALL_S3_*`），并确保公开访问域名仅开放读权限。
- [ ] **健康检查与监控**：容器编排或负载均衡器分别对接 `/health/live`（存活探针）与 `/health/ready`（就绪探针），并开启 `APP_MODULE_MALL_OPS_RECONCILE_ENABLED=true` 账本巡检。
