## B · 阶段二 B-2.6 — 演示数据包（通勤 fixture + 12 场景）

> 任务书正文未随总材料同步，按编码计划 §4 阶段二与 PR #14「给 2.7 接线的说明」还原：手写通勤 fixture + 覆盖六条本地规则的演示场景包；如有额外要求请指出，立即补齐。

### 改动内容

1. **`data/demo_commute_fixture.json`** — A 明确点名的「2.6 手写通勤 fixture」：14 条 leg，分钟数由 haversine 按 TRANSIT 25km/h + 5min 候车估算；默认通勤 15、failedLegs 空，D 2.7 `RuleDataProvider.commuteMinutes` 可直接查表。
2. **`data/demo_cases.json`** — 12 个演示场景：C01 全 pass 基线；C02 周一闭馆、C03 跨午休、C04 超 lastEntry（R2.3）；C05 daySpan 超限、C06 缺 origin（R2.4）；C07 绕行指数≈1.78（R3.1）；C08 A→B→A（R3.2）；C09 偏好覆盖不足（R4.1）；C10 预算下界、C11 价格缺失（R4.2）；C12 R2.2 阶段三预备样本。每 case 含 `trip` / `trip_input`（契约 v2 可回放）/ `engine_hints`（tags + categoryRuleKey）/ `expected`。
3. **`data/gen_demo_data.py`** — 可复算生成脚本，重跑覆盖上述两个 JSON。
4. **`docs/b-handover/B-2.6-交付说明.md`** — 数据口径、场景清单、给 D 2.7 的接线指引、自检结果。

### 数据口径

- POI 主数据对齐 B-2.2 的 `poi_knowledge_15条.csv` / `poi_open_period_15点.csv`，不改动已合并文件。
- 7 个坐标高德实测；石室圣心/赵少昂为演示估算，已在 `engine_hints.coordSource` 标注 `demo_estimated`。
- 通勤为手写估算，**非高德实测**，阶段三接真实路径时替换。
- `trip_input` 严格符合 `TripItemsUpdateReq`；`tags` / `categoryRuleKey` 放在 case 顶层 `engine_hints`，避免契约字段漂移。

### 自检

- ✅ 12 场景 JSON 语法 PASS、required 齐全、每天 ≤10 项、时刻/枚举合规
- ✅ `amapPoiId` 除故意的 `TEST_UNKNOWN` 外全部命中知识库
- ✅ 通勤 fixture 覆盖全部 14 条 leg，生成脚本可复算
- ✅ 六条本地规则 + R2.2 均有样本；未触碰 Java / 前端代码

### 待确认

- 若任务书正文有额外交付项，请发我补齐。
- C12（R2.2）阶段二引擎不实现，接线时先跳过其 finding 断言；阶段三回测。
- 拿到高德 Key 后可实测替换估算坐标与通勤分钟。
