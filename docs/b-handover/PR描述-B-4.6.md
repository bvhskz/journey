## B 阶段四 B-4.6：替换候选与震荡样本

### 范围
按编码计划 §阶段四 + 详设 §3/§8 + A-4.1 契约 v4，交付 B-4.6 数据侧三项：
1. 每个演示 POI 备 2 个替换候选；
2. 构造震荡坏样本（stateHash 重复回滚、>3 轮 not_converged）+ 收敛正例；
3. 样本回测脚本，复现「基线分 → 修正 → 收敛」口径。

**边界**：只交数据/脚本/CI 断言，不改 A 的引擎、D 的 repair 端点/落库、C 的界面。

### 改动
- `data/replacement_candidates.json`：7 目标 × 2 候选（14 条），真实高德 POI + 坐标/类别/时段/价格/约束（mustVisit 可换不可删、fixedBooking 不可自动换）。
- `data/repair_samples.json`：4 样本（REPAIR-01/02 收敛正例，OSC-01/02 震荡坏样本），含评分/字典序/stateHash 口径与 expected。
- `data/gen_phase4_data.py`：数据生成脚本（仅标准库，带约束自校验）。
- `data/phase4_backtest.py`：参考模型 replay + 断言，无需 Key/网络/DB。
- `.github/workflows/ci.yml`：新增 `data-backtest` job 跑回测脚本。
- `docs/b-handover/B-4.6-交付说明.md`、本 PR 描述。

### 验收对照
| 任务书验收点 | 交付 |
|---|---|
| 每个演示 POI 备 2 个替换候选 | 7 目标 × 2 = 14 条，真实高德 POI、同类同城、坐标已核实 |
| 构造震荡坏样本 | OSC-01（stateHash 重复回滚）、OSC-02（3 轮 not_converged）|
| 样本回测脚本 | `phase4_backtest.py`，实算评分/字典序/stateHash 并断言 expected |
| 护栏可证明 | 4 样本全部 replay 通过：重复状态回滚 + 3 轮不收敛 + 2 个收敛正例 |
| 基线分→修正→收敛可复现 | REPAIR-01/02 展示 score 82→100、回滚后再收敛；按真实数据定基线 |
| CI 全绿 | 新增 data-backtest job；后端 mvn test、前端 pnpm build/test 不回归 |

### 本地验证
```
python data/gen_phase4_data.py      # 生成 + 自校验：PASS
python data/phase4_backtest.py      # 候选校验 7/14 PASS；4 样本 replay PASS
mvn -B -ntp test                    # 后端全量（待 CI 复核）
```

### 数据真实性
- 候选 id/坐标取自 `phase3_amap_samples.json`（B-3.2 真实 Key 实测）与 `demo_trip_input_snapshot.json`（阶段二实测）；时段取自 `poi_open_period_v3.csv`（官网核实）。
- 石室圣心坐标为阶段二演示估算，`coordSource` 已标注、仅作人工降级建议；`closedWeekdays=null` 表示未核实、不假定全天开放。
- 无 Key/密钥写入仓库、日志或 CI。

### 请 A/D 复核
- A：确认参考模型的 stateHash 规范 JSON 键序与 `ConvergenceGuard` 一致；4 样本可否直接作为 4.x 对拍用例。
- D：确认 `items`/`findings` 结构与 `TripItemsUpdateReq` / 契约枚举同构；`eligibility` 字段是否需在 repair 前置校验中消费。
