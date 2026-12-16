## B-5.2 数据终审与素材（阶段五 M6）

按编码计划 §阶段五 + 契约 v5 交接说明 §5 完成 B 的三块职责：演示数据终版、静态地图兜底素材、POI 备选库终版核对。基线 main `dd3ba5d`（契约 v5.0.0）。

### 1. 演示数据终审（25 条全核实）
- `data/poi_knowledge_final.json`：25 条终版（20–30 区间），整合坐标 / 开放时段 / 闭馆推导 / tags；置信度 HIGH 10 / MEDIUM 15，均带可追溯来源。
- `data/poi_final_audit.json`：逐条 8 维度核对，PASS 15 / PASS_WITH_NOTES 10；固化 3 条终审发现：
  - **AUDIT-01(P1)** `B00140U00B` 历史错配（样本写「光孝寺」，官方为「六榕寺」）→ 终版按官方 id→name 纠正；
  - **AUDIT-02(P2)** 7 条缺实测坐标 → 标 null 不编造，均不在演示 7 点，不阻塞演示；
  - **AUDIT-03(P2)** 3 条价格未核实 → null 走 DB 兜底。
- 口径冻结：终审后数据冻结，阶段六仅修缺陷，口径变更走详设 §3 流程。

### 2. 静态地图兜底素材（给 C 5.4）
- `frontend/public/demo/static-map-day1.svg` / `day2.svg`：用演示 7 点真实高德坐标投影的离线示意图，黑白友好，**不含 Key / 邀请码**。
- `data/static_map_manifest.json`：路径约定（`/demo/static-map-dayN.svg`）、demo 坐标与 bbox、C 端 `<img>` 降级用法。
- 对齐契约 v5 `GET /api/trips/{id}/static-map`（失败 40401 降级）；Key 只在服务端。

### 3. POI 备选库终版核对
- `replacement_candidates.json`（7×2=14 候选）状态为终版；tags 全链路与闭馆日口径一致，无需改动，随本 PR 回测覆盖。

### 4. CI / 自检
- `.github/workflows/ci.yml`：`data-backtest` job 增加 `python data/phase5_audit_check.py`（只读校验：条数 / 演示坐标 / 名称映射 / 素材 / 幂等 / 脱敏）。
- 生成脚本 `gen_phase5_final.py` 幂等（重跑 md5 一致）、内置脱敏自检。
- 自检：`gen_phase5_final.py` PASS、`phase5_audit_check.py` PASS、`phase4_backtest.py` 42 样本回归 PASS；后端全量与前端 build 结果见 CI。

### 5. 给各角色
- **C**：兜底素材路径见交付说明 §3.2，demo 坐标见 manifest。
- **A / D**：终版数据口径见交付说明 §2.4；本阶段未改引擎与端点。

> 任务书附件截至交付未同步；按编码计划与契约 v5 口径产出，若附件有额外字段要求，合并前可再校准结构。
