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
├─ .github/       CI（后端 mvn test + 前端 pnpm build）
└─ .npmrc         npmmirror 源
```

## 当前进度（阶段一）

已完成：

- GitHub Actions 两个 job：后端 `mvn test`、前端 `pnpm build`（PR 与任意分支 push 均触发）
- Spring Boot 4.1.1 骨架、`application.yml`（local）、`GET /api/health`
- 统一响应 `{status,message,success,data,traceId}`、10 个错误码、`GlobalExceptionHandler`
- `TraceIdFilter`（响应头 `X-Trace-Id` + 日志 MDC）、`InviteCodeFilter` 骨架（未配置邀请码时放行）
- `docs/openapi.yaml` v1：`POST /api/trips`、`GET /api/trips/{id}`、`GET /api/health` + 统一错误响应
- 前端类型生成脚本、MockMvc 契约冒烟测试

待办（按实施计划分工）：

- D：Flyway `V1__init.sql`（14 表）、Trip/TripDay/TripItem 实体与仓储、`POST/GET /api/trips`
- C：五步导航壳、步骤 1 表单、API 封装（类型取自本仓库生成）
- B：POI 数据、高德/大模型连通性

> 阶段一骨架不连接数据库也能启动：Flyway 默认关闭，Hikari 延迟建连，JPA 不做启动期元数据探测。
> D 落 `V1__init.sql` 后，用 `FLYWAY_ENABLED=true` 与 `DB_*` 环境变量开启真实迁移。

## 本地启动

### 0. 版本

| 组件 | 版本 |
|---|---|
| JDK | 21（本机验证 21.0.10） |
| Maven | 3.9+（本机验证 3.9.14） |
| Spring Boot | 4.1.1 |
| springdoc-openapi | 3.2.1 |
| MySQL | 9.x（本机验证 9.7.4，服务名 MySQL97，端口 3307） |
| Node | 20+（CI 20；本机验证 22.22.2） |
| pnpm | 12.4.1 |
| Vue / Vite / TypeScript | 3.5.47 / 8.4.1 / 5.9.3 |

### 0.1 MySQL 环境记录（T1.9）

按《编码实施计划》§3.2 验收要求，记录各机 `SELECT VERSION()`、字符集与时区。

| 机器 | 机型 | MySQL 版本 | 端口 | 字符集 / 排序规则 | 时区 | Flyway 结果 | 记录时间 |
|---|---|---|---|---|---|---|---|
| 方梓权（D） | LAPTOP-OKHBICE3 | **9.7.4** | 3307 | utf8mb4 / utf8mb4_0900_ai_ci | Asia/Shanghai（`@@time_zone=SYSTEM`，连接串强制 serverTimezone） | V1+V2+V3 一次成功，14 张业务表 + 7 条类别规则 | 2026-12-08 |
| 第二台机（B） | 待填 | 待填 | 待填 | 待填 | 待填 | 待填 | 待填 |

> **说明**
>
> - 本机同时保留 MySQL 5.7.33（服务名 `MySQL`，端口 3306）作为退路；9.x 实例服务名为 `MySQL97`、端口 3307，两者并存互不影响。
> - 验收文档原写 9.4.0，实际采用 **9.7.4**（9.x 系列更新版本）。Flyway 启动时提示
>   `Using MySQL 9.7 which is newer than the version Flyway has been verified with.`
>   `The latest verified version of MySQL is 9.4.`，属正常提示，迁移全部成功。
> - 字符集统一 `utf8mb4`；9.x 默认排序规则为 `utf8mb4_0900_ai_ci`，与 5.7 的 `utf8mb4_general_ci` 不同，不影响本项目。
> - 连接 9.x 实例需显式指定端口，例如 `jdbc:mysql://localhost:3307/journey?...`。
> - 已知告警：`V1__init.sql` 中 `TINYINT(1)` 的显示宽度写法在 MySQL 8.0.17+/9.x 已废弃
>   （`Error Code: 1681`），当前仅告警、不影响迁移；若后续版本移除该写法，需改为 `TINYINT`。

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
```

MockMvc 冒烟样板见 `backend/src/test/java/com/journey/api/ContractSmokeTest.java`：验证统一响应、
traceId 透传、非法请求（405）与未知路径（404）的统一错误格式。

## 接口约定

- 统一响应：`status` 成功为 0、失败为错误码；`message` 成功为空、失败不含密钥与堆栈；
  `data` 失败为 `null`；`traceId` 同时写入 `X-Trace-Id` 响应头与日志 MDC。
- 错误码：`40001/40101/40301/40401/40901/42201/42901/50001/50201/50301`（含义与 HTTP 映射见详设表 6-2）。
- 写接口（POST/PUT/PATCH/DELETE）需携带 `X-Invite-Code`；阶段一 `app.invite-code` 为空时整体放行，
  M10 接入后强制校验，邀请码不得进入前端 bundle 与日志。
- v1 冻结范围：`POST /api/trips`、`GET /api/trips/{id}`、`GET /api/health` 与统一错误响应。
  其余接口（generate/validate/repair/report 等）在阶段二起追加，变更必须先改 `docs/openapi.yaml`。

## CI

`.github/workflows/ci.yml`：任意分支 push 与 PR 触发。

- `backend`：Temurin JDK 21 + Maven 缓存，使用 `.mvn/settings.xml` 阿里云镜像，执行 `mvn test`
- `frontend`：pnpm 12.4.1 + Node 20 + pnpm 缓存，执行 `pnpm install --frozen-lockfile`、
  `pnpm gen:types`、`pnpm build`

## 协作约定

- `main` 保护，短分支 `feature/<功能>-<姓名缩写>`，PR 至少 1 人评审，Conventional Commits
- 接口变更：先改 `docs/openapi.yaml`，前端重新生成类型，双方在 PR 中确认
- 数据库变更一律走 Flyway，禁止手改表后不同步
