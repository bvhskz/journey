## B · 阶段三 B-3.6 —— 高德适配器（search/detail/direction/staticMap）

> 任务书 `B-3.6-高德适配器.md` 未随总材料同步，按编码计划 §4 阶段三 B、详设 §5 集成层、`domain/map` 域接口与 A-3.5 交接说明还原。
> 本轮**只做适配器生产代码**；缓存 / 限流 / 编排接线属 D-3.7，POI 数据与归一化样本已在 B-3.2（PR #23，已合并）。

### 本轮整改（针对 A 的 PR #27 review）

| 级别 | 意见 | 整改 |
|---|---|---|
| P0-1 | `staticMapUrl` 返回含 Key 的 URL，前端会泄露 Web Service Key | 删除该 API；改为 `staticMapProxyPath`（返回**不含 Key** 的 `/api/map/staticmap?...` 相对路径）+ `staticMapPng`（后端调用 `/v3/staticmap` 取图返回 PNG `byte[]`，Key 只在服务端）。单测改为断言不含 Key |
| P0-2 | 缺真实 Key 冒烟证据 | 新增 `AmapMapAdapterLiveTest`（`@EnabledIfEnvironmentVariable(named="AMAP_KEY", matches=".+")`，CI 自动跳过），用本人 Key 实测 5/5 通过；脱敏记录见交付说明 §3.2 |
| P1 | 高德成功但无路线时抛 `AMAP_TIMEOUT`，D 无法记负缓存 | `direction` 无 `paths/transits` 或 duration 缺失时**返回 `null`**，与真正超时/限流区分 |
| P2 | TRANSIT 缺 city 不应记 AMAP_TIMEOUT | 改抛 `IllegalArgumentException`（调用方参数错误） |
| P2 | 补 timeout / 5xx / no-route 单测 | 均已补，HTTP 超时、静态图 5xx、步行+公交 no-route |
| P2 | 429 不重试建议同步修订任务书 | 保持 429 直接透传 `RATE_LIMITED` 给 D-3.7 的 3QPS 控制；请 A 确认是否需修订任务书 |
| P2 | 3.6 不缓存应写明 | 交付说明 §2.4 / §4 已明确缓存键与负缓存归 D-3.7 |
| P2 | staticMap 需 markers/path 与 C 对齐 | 当前仅 center/zoom/size；请 C 确认报告页是否需 markers/path 参数，确认后补 |

### 交付内容

1. **`AmapMapAdapter`**（`infra/map`）：实现 `PoiSearchService`（`searchPoi` / `detail`）与 `RouteProvider`（`direction`），静态图提供不含 Key 的代理路径 + 后端取图。
2. **高德端点**：`/v3/place/text`（含周边 `/around`）、`/v3/place/detail`、`/v3/direction/{walking,driving,transit/integrated}`、`/v3/staticmap`。
3. **失败口径**：`MapServiceException` + `UnknownReason`——10003/10044/10045 → AMAP_QUOTA；10004/10014/10015/10019/10020/10021 → RATE_LIMITED；其它（超时/KEY错误/非JSON/5xx）→ AMAP_TIMEOUT。3 次尝试、指数退避、HTTP 429 不重试。
4. **密钥红线**：Key 只从 `AMAP_KEY` 环境变量读取，不入库、不写 yml 默认值、不打印（日志只记脱敏尾号）；静态图 Key 只在服务端请求使用，不下发前端。
5. **单测**：18 项离线 + 5 项 live。

### 验证

- `mvn -B -ntp -Dtest=AmapMapAdapterTest test`：**18/18**。
- `mvn -B -ntp test`（无 Key）：**267 run / 0 fail / 5 skipped**，live test 正确跳过，无回归。
- `mvn -B -ntp -Dtest=AmapMapAdapterLiveTest test`（真实 Key，脱敏 `bc7c72…5925`）：**5/5 通过**，83–502 ms，均 `infocode=10000`：
  - `searchPoi("广东民间工艺博物馆","广州")` → `B00140B59N`（广州市）
  - `detail("B00140B59N")` → 名称/城市/坐标/adcode 正确
  - `walking 陈家祠→永庆坊` → 32 分钟（1892s）
  - `driving 沙面→广州塔` → 48 分钟（2927s）
  - `transit 带 city=广州` → 39 分钟（2299s）
- 全仓 Key/Token 扫描无命中；改动文件 LF 换行。

### 请复审

- 请 A/D 确认：`citylimit=false` 跨城口径、`route.paths[0]`/`route.transits[0]` 投影、无路线返回 `null` 供 3.7 记负缓存，是否符合 3.7 接线预期。
- 请 C 确认：静态图报告页是否需 markers/path 参数。
- 请 A 确认：429 不重试是否需在任务书中同步修订。
