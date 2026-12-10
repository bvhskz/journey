## B · 阶段二 B-2.6 — 演示数据包（通勤 fixture + 13 场景）

> 任务书正文未随总材料同步，按编码计划 §4 阶段二与 PR #14「给 2.7 接线的说明」还原。
> **本版按组长 PR #15 review（P0×4 + P1×3 + P2×3）全面修订，并用 main 的 `ValidationEngine` 实跑对齐 expected。**
> 2026-12-10 复审修正：价格表改为 CSV 实际值（广州塔 150–228、南越王 0–10）；`tag_mapping.json` 改为纯数组结构并补 `commercial_street` / `restaurant`；删除旧名重复副本。

### 改动内容

1. **`data/commute_fixture.json`** — 手写通勤 fixture，18 条 leg，键为 `amapPoiId`（测试 POI 退 `name:`），删 `default_commute_min`，缺 leg 返回 null；含任务书点名 V3/V4 必需腿。D 2.7 `commuteMinutes` 直接查表。
2. **`data/violation_samples.json`** — 13 个演示场景：C01 全 pass 基线；C02 周一闭馆、C03 跨午休、C04 任务书原样本双 FAIL；C05 daySpan、C06 缺 origin；C07 绕行、C08 折返；C09 偏好、C10 预算下界、C11 价格未知；C12 R2.2 阶段三预备；C13 N/A 分支全覆盖。每个 case 的 `expected` 为引擎实跑全量 findings。
3. **`data/tag_mapping.json`** — 9 POI 的 `poiTags`（纯数组）+ 5 类 `categoryTags`，`poiTags` 优先，供 D 2.7 `tagsOf` 读取；A 已确认。
4. **`data/expected_from_engine.json`** + **`backend/.../B26Replay.java`** + **`data/export_replay_tsv.py`** — 复验工具链，引擎实跑生成 expected，可复算比对；`B26Replay` 为 test-only 工具，A 确认保留。
5. **`data/demo_trip_input_snapshot.json`** — 补 `_meta.expected`（C01 实跑 16 条）。
6. **`data/gen_demo_data.py`** — 可复算脚本；旧文件名 `demo_cases.json` / `demo_commute_fixture.json` 副本已删除，只保留任务书文件名。

### 按 review 修订（P0 / P1 / P2）

- **P0-1** C04 改任务书原样本广东省博物馆周日 16:30，实跑确认 R2.3 FAIL + R2.4 FAIL（daySpan 9h30）。
- **P0-2** 新增 C13 N/A 场景（Day1 1 项、Day2 空日、tags=[]），覆盖 R2.4/R3.1/R3.2/R4.1 N/A 分支。
- **P0-3** 新增 `tag_mapping.json`，解决 D 2.7 `tagsOf` 依赖与 R4.1 恒 WARN；结构按任务书示例（纯数组），A 已确认。
- **P0-4** 通勤 fixture 键改 amapPoiId、删 `default_commute_min`，与 D「缺失 leg → null」一致。
- **P1-5/6/7** expected 按引擎实跑补全并统一为契约枚举 + reason 码 + itemRef；基线快照补 `_meta.expected`。
- **P2-8/9/10** 文件名对齐任务书、补 V3/V4 必需腿、交付说明补 7 POI 价格映射、脚本输出 LF。

### 数据口径

- POI 主数据对齐 B-2.2，不改动已合并文件；7 个坐标高德实测，石室/赵少昂为演示估算。
- 通勤为手写估算（非高德实测），阶段三替换；`trip_input` 严格符合 `TripItemsUpdateReq`。
- expected 由 main 的 `ValidationEngine` + 内存 provider（B-2.2 CSV 数据，缺 origin 返回 null，与 D 2.7 一致）实跑生成。

### 自检

- ✅ **13 case 的 expected 与引擎实跑逐条 ALL MATCH**（含 C04 双 FAIL、C13 N/A、C06/C11 unknown 分支）
- ✅ 通勤 fixture 18 legs（amapPoiId 键，无默认通勤）；tag_mapping 9 POI + 5 类
- ✅ 价格表与 CSV 一致；旧名副本已删除，只保留任务书文件名
- ✅ 场景结构、交叉引用、契约字段合规；未触碰 Java 生产代码 / 前端代码

### 待确认

- C12（R2.2）阶段二引擎不实现，接线时跳过该 case 断言；阶段三回测。
- 石室/赵少昂坐标与通勤分钟为演示估算，拿到高德 Key 后可实测替换。
