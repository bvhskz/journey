## B-5.2 数据终审与素材（阶段五 M6）· 复审返修版

按编码计划 §阶段五 + 契约 v5 交接说明 §5 完成 B 的三块职责：演示数据终版、静态地图兜底素材、POI 备选库终版核对。基线 main `dd3ba5d`（契约 v5.0.0）。

**返修记录**：本 PR 已经两轮评审返修——
- 首轮（2026-12-16 04:56，`CHANGES_REQUESTED`）：P0-1 开放时段/闭馆日全量算错、P1-1 缺阈值回测文档、C 侧素材/适配器确认项 → commit `3dbee6b` 修复；
- 复审（2026-12-16 10:03，`CHANGES_REQUESTED`）：P1-2 extraSessions 46 条重复、P2-1 C03 元数据错、P2-2 阈值文档两处笔误、P2-3 适配器格式 → 本次提交修复。

### 1. 演示数据终审（25 条全核实）
- `data/poi_knowledge_final.json`：25 条终版，整合坐标 / 开放时段 / 闭馆推导 / tags；置信度 HIGH 10 / MEDIUM 15，均带可追溯来源。
- **开放时段/闭馆日（P0-1 已修）**：ISO 口径 1=周一…7=周日（与源 CSV / 后端 `JpaRuleDataProvider` 一致）；陈家祠 `[2]`、广东省博物馆/南越王/石室圣心/黄埔 `[1]`、广州塔等 `[]`。
- **重复会话（P1-2 已修）**：三来源按优先级 `15点.csv > v3.csv > 核实稿.csv` 合并，按 `(open,close,lastEntry)` 逐 `(poi,weekday)` 去重；消除 `核实稿.csv`（46 行旧副本）造成的 46 条重复 extraSessions。全库 175 时段 / 10 条真实多时段（石室圣心 4 + 赵少昂旧居 6）。
- `data/poi_final_audit.json`：逐条 8 维度核对，PASS 15 / PASS_WITH_NOTES 10；固化 3 条终审发现：AUDIT-01（L10 为故意构造的 R1.1 相似度边界样本，非数据错配）、AUDIT-02（7 条缺坐标标 null）、AUDIT-03（3 条价格未核实标 null）。口径冻结。

### 2. 静态地图兜底素材（给 C 5.4）
- `frontend/public/demo/static-map-day1.svg` / `day2.svg` / `static-map-c03-day1.svg`：三张离线 SVG（800×560），用真实高德坐标投影，黑白友好，**不含 Key / 邀请码**；day2 右侧标签越界已修。
- **C03 元数据（P2-1 已修）**：从 `violation_samples.json` 的 `C03_LUNCH_SEGMENT` 读取真实字段（`requestedStartTime=12:30`、`mustVisit=false`、`fixedBooking=false`），SVG 与 manifest 同步，不再硬编码 10:00/必去。
- `data/static_map_manifest.json`：路径约定（`/demo/static-map-dayN.svg`、C03 用 `/demo/static-map-c03-day1.svg`）、demo 坐标与 bbox、C 端 `<img>` 降级用法、canvas 800×560。
- 对齐契约 v5 `GET /api/trips/{id}/static-map`（失败 40401 降级）；Key 只在服务端。

### 3. 阈值回测建议（P1-1 交付，P2-2 已修笔误）
- 新增 `docs/b-handover/B-5.2-阈值回测建议.md`：R1.1=0.6 / R2.1=10 / R3.1=1.20 / R4.1=0.50 四阈值均维持初始值；R1.1/R2.1 有空档证据，R3.1/R4.1 标注样本不足待阶段六补。
- 修正：§1 R1.1 样本 Failed/PASS 计数（可判定 12 条 FAIL 3 / PASS 9 + UNKNOWN 2），§4 C03 触发规则改为 `R2.3 FAIL`（12:30 落午休断档）→ 1 轮 `MOVE_TO_OPEN`。C03 演示 88→100 不受影响。

### 4. 适配器 staticMap 重载（给 D 5.3，P2-3 已修格式）
- 保留 4 参版；新增 5 参宽高版（对齐 D 侧签名，消除合并冲突）与 7 参版（宽高 + markers + 折线，不改 v5 端点契约）。
- **格式按高德官方文档核对**：`size=800*560`、`markers=large,,1:lng,lat|…`（样式段 size,color,label）、`paths=5,0x0000FF,1,,:lng,lat;…`（复数 + 样式前缀）；单点（C03）不发 paths。Key 仅服务端，错误映射与 4 参一致。
- 单测覆盖 800×560、markers/paths 编码与顺序、单点不发 paths、无 Key 泄露、宽高校验、错误映射不变。

### 5. POI 备选库终版核对
- `replacement_candidates.json`（7×2=14 候选）状态为终版；tags 全链路与闭馆日口径一致，无需改动，随本 PR 回测覆盖。

### 6. CI / 自检
- `.github/workflows/ci.yml` 的 `data-backtest` job 运行 `python data/phase5_audit_check.py`（只读校验：条数 / 演示坐标 / 开放时段逐 POI 对拍 / **时段多重集去重** / 闭馆日硬断言 / 素材 / 幂等 / 脱敏）。
- 自检：`gen_phase5_final.py` PASS（幂等 + 脱敏）、`phase5_audit_check.py` PASS、`phase4_backtest.py` 42 样本回归 PASS；`AmapMapAdapterTest` PASS；后端全量 443 通过 / 5 skipped、前端 build + 63/63；远端 CI 三项全绿。

### 7. 给各角色
- **C**：兜底素材路径见交付说明 §3.2（C03 用 `/demo/static-map-c03-day1.svg`），demo 坐标见 manifest，画布统一 800×560。
- **A**：四阈值均维持初始值见 `B-5.2-阈值回测建议.md`（R3.1/R4.1 请阶段六补样本）；AUDIT-01 请 5.5 确认按故意边界样本保留。
- **D**：`AmapMapAdapter` 三种 staticMapPng 签名见交付说明 §3.4，请在 5.8 前切换并统一 800×560；注：D 侧反射探测签名需改为 `(double,double,int,int,int,List.class,boolean.class)`（元素 `MapPoint`），不再用 `(…,List,List)` 传 `double[]`。
