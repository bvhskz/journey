## B · 阶段三 B-3.6 —— 高德适配器（search/detail/direction/staticMap）

> 任务书 `B-3.6-高德适配器.md` 未随总材料同步，按编码计划 §4 阶段三 B、详设 §5 集成层、`domain/map` 域接口与 A-3.5 交接说明还原。
> 本轮**只做适配器生产代码**；缓存 / 限流 / 编排接线属 D-3.7，POI 数据与归一化样本已在 B-3.2（PR #23，已合并）。

### 交付内容

1. **`AmapMapAdapter`**（`infra/map`）：实现 `PoiSearchService`（`searchPoi` / `detail`）与 `RouteProvider`（`direction`），另提供 `staticMapUrl`。
2. **高德端点**：`/v3/place/text`（含周边 `/around`）、`/v3/place/detail`、`/v3/direction/{walking,driving,transit/integrated}`、`/v3/staticmap`。
3. **失败口径**：统一抛 `MapServiceException` 并带 `UnknownReason`——10003/10044/10045 → AMAP_QUOTA；10004/10014/10015/10019/10020/10021 → RATE_LIMITED；其它（含超时/KEY错误/非JSON）→ AMAP_TIMEOUT。3 次尝试、指数退避、HTTP 429 不重试。
4. **密钥红线**：Key 只从 `AMAP_KEY` 环境变量读取，不入库、不写 yml 默认值、不打印；未配置时 `available()=false` 且调用不发包。
5. **单测**：新增 13 项本地 HttpServer 投影测试（无外网、无真实 Key），覆盖字段映射、跨城检索、步行/驾车/公交、错误码、重试、静态图 URL。

### 验证

- `mvn -B -ntp -Dtest=AmapMapAdapterTest test`：13/13 通过。
- `mvn -B -ntp test`：**257/257 全绿**（原 244 + 新增 13），无回归；无 Key 时 Spring 上下文正常启动。
- 全仓 Key/Token 扫描无命中；改动文件 LF 换行。

### 请复审

- 请 A/D 确认：R1.2 检索 `citylimit=false` 的跨城口径、`route.paths` 字段投影、TRANSIT 缺城市记 AMAP_TIMEOUT 是否符合 3.7 接线预期。
