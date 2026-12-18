# 智能行程助手（journey）

第十一组课程项目。用户输入目的地、日期、天数、节奏、预算与偏好后，系统生成或导入行程，
按 R1–R4 规则完成 POI 真实性、时空可行性、序列与偏好/预算校验，自动修正并输出带证据的评分报告。

- 后端：Java 21 + Spring Boot 4.1.1 + JPA/Flyway + MySQL 9.4 + springdoc
- 前端：Vue 3 + TypeScript + Vite（五步向导 + 报告页）
- 接口契约：[docs/openapi.yaml](docs/openapi.yaml) 是唯一实现依据；前端类型由它生成，禁止手写接口类型

## 目录结构

```
journey/
├─ backend/       Spring Boot · Maven（api/application/domain/integration/infra 分层）
├─ frontend/      Vue 3 + TypeScript + Vite
├─ docs/          openapi.yaml（接口契约）
├─ .mvn/          settings.xml（阿里云 Maven 镜像）
├─ .github/       CI（后端 mvn test + 前端 pnpm build/test）
└─ .npmrc         npmmirror 源
```

## 当前进度

阶段一已完成：

- GitHub Actions 两个 job：后端 `mvn test`、前端 `pnpm build` + `pnpm test`（PR 与任意分支 push 均触发）
- Spring Boot 4.1.1 骨架、`application.yml`（local）、`GET /api/health`
- 统一响应 `{status,message,success,data,traceId}`、10 个错误码、`GlobalExceptionHandler`
- `TraceIdFilter`（响应头 `X-Trace-Id` + 日志 MDC）、`InviteCodeFilter` 骨架（未配置邀请码时放行）
- `docs/openapi.yaml` v1：`POST /api/trips`、`GET /api/trips/{id}`、`GET /api/health` + 统一错误响应
- 前端类型生成脚本、MockMvc 契约冒烟测试
- D：Flyway V1–V3、Trip/TripDay/TripItem 实体与仓储、`POST/GET /api/trips`
- C：五步导航壳、步骤 1 表单与回显、API 封装、Vitest 冒烟

阶段二已完成（M3，tag `v0.2.0`）：

- 2.1 契约与域接口：openapi v2 追加 `items / validate / job / report` 四端点，
  Finding / Job / Report DTO 与枚举入库，前端类型重新生成
- 2.2 知识库与开放时段：15 条 POI 知识 + 7 个演示 POI 完整周时段 CSV（B，已合入）
- 2.3 三页界面 mock：步骤 2/3/4 在 mock 数据上完整可用（C，已合入）
- 2.4 任务链机制：items/validate/job/report 骨架与异步任务链（D，已合入）
- 2.5 调度器与六条规则：`ScheduleEngine` + `TimelineScheduler` +
  R2.3/R2.4/R3.1/R3.2/R4.1/R4.2，领域单测覆盖全部判定分支
- 2.6 演示数据包：两日游基线、通勤/标签 fixture、12 个可运行场景（B，已合入）
- 2.7 编排器接线：真实规则引擎接入任务链，reportSnapshot / datasourceVersions 落库（D，已合入）
- 2.8 全链真数据接线：步骤 2/3/4 接真实 API，无 mock 残留（C，已合入）
- 2.9 M3 验收：八条全过；后端 190 单测 + 8 集成、前端 19 测试；tag `v0.2.0`

阶段三已完成（M4，tag `v0.3.0`）：

- 3.1 契约 v3/v3.1/v3.2：`preferences/parse`、`generate`、`import`、无 trip 偏好解析、
  `PUT /api/trips/{id}/preferences`；Report 版本块六项字段自 v3 起冻结
- 3.2 联网规则数据与样本：POI 知识/开放时段/别名表/标注样本（B，已合入）
- 3.3 生成/导入 UI 与报告页骨架（C，已合入）
- 3.4 生成链路与任务真实流转：`GenerationService` / `TripParser`、
  report_snapshot 与 datasourceVersions 落库（D，已合入）
- 3.5 联网四规则：R1.1/R1.2/R2.1/R2.2 接入真实高德与大模型（A，已合入）
- 3.6 高德适配器：`AmapMapAdapter` search/detail/direction/staticMap（B，已合入）
- 3.7 缓存限流与 NETWORK 接线：两层缓存、3QPS / 入站限流、NETWORK 阶段真实推进（D，已合入）
- 3.8 全链真数据：前端生成→导入→校验→报告真数据，无 mock（C，已合入）
- 3.9 M4 验收：九条全过；后端 385 单元 + 8 集成、前端 38 测试；tag `v0.3.0`

阶段四已完成（M5，tag `v0.4.0`）：

- 4.1 契约 v4：`POST /api/trips/{id}/repair`、`Report.repairTrace`、
  `score` / `status` / `iterations` 启用、`ActionCode` 定稿（A，已合入）
- 4.2 步骤 5 界面 mock：评分卡 / 扣分账本 / Top3 / 一键修正 / 轨迹 / 前后对比 / 恢复演示（C，已合入）
- 4.3 修正任务链：202 + 10 秒幂等 + 并发保护、V8/V9 迁移、`repair_trace` 落库、
  修正新建 run 不覆盖旧 run（D，已合入）
- 4.4 修正引擎：四动作（替换 / 移时段 / 重排 / 删项）+ 增量重校验 + 字典序接受/回滚（A，已合入）
- 4.5 护栏与评分：stateHash 去重回滚、≤3 轮、cappedPenalty 同日≤2/trip≤1 与评分公式全分支单测（A，已合入）
- 4.6 替换候选 / 震荡样本 / 回测脚本与真实基线口径：C03 基线 88 → 1 轮 `MOVE_TO_OPEN` → 100 `CONVERGED`（B，已合入）
- 4.7 步骤 5 + 报告页真接线：全交互无 mock，报告页含修正轨迹、旧 run 可读（C，已合入）
- 4.8 集成测试与报告收口：440 单元 + 55 集成；幂等/并发/失败路径/报告一致性/迁移全覆盖（D，已合入）
- 4.9 M5 验收：九条全过；后端 440 单元 + 55 集成、前端 63 测试；tag `v0.4.0`

下一阶段：阶段五（前端完整与可演示版本，M6），见实施计划。

> 阶段一骨架不连接数据库也能启动：Flyway 默认关闭，Hikari 延迟建连，JPA 不做启动期元数据探测。
> D 落 `V1__init.sql` 后，用 `FLYWAY_ENABLED=true` 与 `DB_*` 环境变量开启真实迁移。

## 本地启动

### 0. 版本

| 组件 | 版本 |
|---|---|
| JDK | 21（本机验证 21.0.6） |
| Maven | 3.9+（本机验证 3.9.12） |
| Spring Boot | 4.1.1 |
| springdoc-openapi | 3.2.1 |
| MySQL | 9.4.0（Innovation 版；本机服务已运行） |
| Node | 22.12+（CI 22；本机验证 22.22.2；Vitest 5 要求） |
| pnpm | 12.4.1 |
| Vue / Vite / TypeScript | 3.5.47 / 8.4.1 / 5.9.3 |
| Vitest | 5.1.2 |

### 1. 后端

国内网络先配置阿里云 Maven 镜像（二选一）：

```bash
cp .mvn/settings.xml ~/.m2/settings.xml
```

或者每次显式指定：

```bash
mvn -s .mvn/settings.xml -f backend/pom.xml spring-boot:run
```

启动后验证：

```bash
curl http://localhost:8080/api/health
```

期望返回统一响应，`status=0`、`data.status=UP`，响应头带 `X-Trace-Id`：

```json
{"status":0,"message":"","success":true,"data":{"status":"UP","version":"0.1.0","timestamp":"...","components":{"app":"UP"}},"traceId":"..."}
```

- Swagger UI：<http://localhost:8080/swagger-ui.html>（加载仓库内 `docs/openapi.yaml`，与代码自动生成文档并存）
- 契约原文：<http://localhost:8080/openapi.yaml>
- 自动生成文档：<http://localhost:8080/v3/api-docs>

数据库连接（阶段一可不配；D 建表后使用）：

| 环境变量 | 默认值 |
|---|---|
| `DB_URL` | `jdbc:mysql://localhost:3306/journey?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false` |
| `DB_USERNAME` | `root` |
| `DB_PASSWORD` | 空 |
| `FLYWAY_ENABLED` | `false` |

> **旧库升级注意**：Flyway 默认关闭（`FLYWAY_ENABLED=false`）。若本机库建库早于后续迁移（例如阶段二/三的旧库缺 V8 `repair_trace` 新列），请以 `FLYWAY_ENABLED=true` 启动一次让 Flyway 校验/迁移到最新版本（当前 V9），不要只手工改表导致 schema 漂移；新库直接开启 Flyway 全量迁移即可。

### 2. 前端

```bash
pnpm --dir frontend install
pnpm --dir frontend gen:types   # docs/openapi.yaml → frontend/src/api/types.gen.ts
pnpm --dir frontend dev         # http://localhost:5173，/api 代理到 8080
```

构建（与 CI 一致）：

```bash
pnpm --dir frontend build
```

### 3. 测试

```bash
mvn -s .mvn/settings.xml -f backend/pom.xml test
pnpm --dir frontend test
```

需要数据库的集成测试（`*IT`）由 `mvn -s .mvn/settings.xml -f backend/pom.xml verify` 执行，
需配置 MySQL 与 `DB_URL` / `DB_USERNAME` / `DB_PASSWORD`；CI 只跑无库单元测试 `mvn test`。

MockMvc 冒烟样板见 `backend/src/test/java/com/journey/api/ContractSmokeTest.java`：验证统一响应、
traceId 透传、非法请求（405）与未知路径（404）的统一错误格式。
前端 Vitest 冒烟见 `frontend/src/StepNav.spec.ts`：五步渲染、路由跳转与步骤高亮同步。

## 接口约定

- 统一响应：`status` 成功为 0、失败为错误码；`message` 成功为空、失败不含密钥与堆栈；
  `data` 失败为 `null`；`traceId` 同时写入 `X-Trace-Id` 响应头与日志 MDC。
- 错误码：`40001/40101/40301/40401/40901/42201/42901/50001/50201/50301`（含义与 HTTP 映射见详设表 6-2）。
- 写接口（POST/PUT/PATCH/DELETE）需携带 `X-Invite-Code`；阶段一 `app.invite-code` 为空时整体放行，
  M10 接入后强制校验，邀请码不得进入前端 bundle 与日志。
- v2（阶段二）在 v1 基础上追加：`PUT /api/trips/{id}/items`、`POST /api/trips/{id}/validate`、
  `GET /api/validation-jobs/{jobId}`、`GET /api/trips/{id}/report`。
- v3（阶段三）追加：`POST /api/trips/{id}/preferences/parse`、`POST /api/trips/{id}/generate`、
  `POST /api/trips/{id}/import`；Report 版本块六项字段自 v3 起冻结。
- v3.1 追加无行程的 `POST /api/preferences/parse`（表单阶段先解析偏好）；原 trip 级端点保留兼容，
  Report 冻结结构不变。
- v3.2 追加 `PUT /api/trips/{id}/preferences`（把已确认偏好写回 DRAFT 行程）；Report 冻结结构不变。
- v4.0 追加 `POST /api/trips/{id}/repair`（提交自动修正任务，202+jobId；修正后新建 run、不覆盖旧 run）；
  Report 增 `repairTrace` 修正轨迹并启用 `score`/`status`/`iterations` 语义；动作码 `ActionCode` 定稿。
  其余接口（export/admin 等）在后续阶段追加，变更必须先改 `docs/openapi.yaml`。

## CI

`.github/workflows/ci.yml`：任意分支 push 与 PR 触发。

- `backend`：Temurin JDK 21 + Maven 缓存，使用 `.mvn/settings.xml` 阿里云镜像，执行 `mvn test`
- `frontend`：pnpm 12.4.1 + Node 22 + pnpm 缓存，执行 `pnpm install --frozen-lockfile`、
  `pnpm gen:types`、`pnpm build`、`pnpm test`

## 协作约定

- `main` 保护，短分支 `feature/<功能>-<姓名缩写>`，PR 至少 1 人评审，Conventional Commits
- 接口变更：先改 `docs/openapi.yaml`，前端重新生成类型，双方在 PR 中确认
- 数据库变更一律走 Flyway，禁止手改表后不同步
