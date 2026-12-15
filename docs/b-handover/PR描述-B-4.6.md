## B 阶段四 B-4.6：替换候选与震荡样本（PR #37 返修版）

> 本轮按 A《B-4.6 验收返修清单》（2026-12-14）整改，P0 四项全修、P1 四项全答复；
> 口径按《编码实施计划 V1.3》附录 D 4.6 执行（原实现按 V1.0 还原，已更新）。

### 范围
1. 每个演示 POI 备 2 个替换候选（真实高德 POI，含开放覆盖校验）；
2. 构造震荡坏样本（stateHash 重复回滚、>3 轮 not_converged）+ MVP 白名单反例 + 跨天封顶样本；
3. **30–50 条样本回测脚本 + 混淆矩阵草稿**（复用阶段三 36 条标注 + 本任务 6 条 = 42 条）。

**边界**：只交数据/脚本/CI 断言，不改 A 的引擎、D 的 repair 端点/落库、C 的界面。

### 改动
- `data/replacement_candidates.json`：7 目标 × 2 候选（14 条）；补 `poiKey`、`closedWeekdays`（CSV 自动推导，黄埔军校=`[1]` 周一闭馆）、`openCoversWeekend`。
- `data/repair_samples.json`：**6 个契约结构样本**（REPAIR-01/02/03 + R42-01 + OSC-01/02），items 用 `TripItemInput`、findings 用契约 `Finding`，含 `trip.days/origin` 与逐轮 `expected.trace`。
- `data/gen_phase4_data.py`：返修版生成器，want 断言 + 幂等。
- `data/phase4_backtest.py`：参考模型 replay + 逐轮断言 + 开放覆盖校验 + **42 样本混淆矩阵草稿**落盘。
- `data/confusion_matrix_draft.json`：混淆矩阵草稿（ALL/规则/场景分组，Wilson 替换点说明）。
- `backend/.../B46ReplayTest.java`：Java 交叉验证（5 个测试：6 样本 + 契约结构 + tripRules + stateHash + 候选约束）。
- `.github/workflows/ci.yml`：`data-backtest` job。
- 交付说明 / PR 描述同步返修。

### 返修响应（P0/P1）
| 编号 | 响应 |
|---|---|
| P0-1 | 42 条样本（30–50 区间）；混淆矩阵 TP=12/FP=0/TN=18/FN=0、Acc=1.0，按规则/场景分组落盘；Wilson 区间预留替换点 |
| P0-2 | 参考模型只自动接受 MVP 四动作；REPAIR-02 全 MVP 重设计；新增 REPAIR-03 反例（非 MVP 仅建议、accepted=false） |
| P0-3 | `tripRules=["R4.1"]`；R42-01 断言 R4.2 按天封顶（baseline capped=19，误当 trip 级为 11） |
| P0-4 | items/findings 改契约结构，A/D 可直接转换进引擎，不再只跑 B 参考模型 |
| P1-1 | 候选补 poiKey；黄埔 closedWeekdays=`[1]`；回测用本地 CSV 核对演示日开放覆盖 |
| P1-2 | stateHash 键序显式写入 meta，Python/Java 同源读取 + 断言；待 A 的 ConvergenceGuard 合入确认最终规范 |
| P1-3 | expected.trace 含 11 个 RepairTraceEntry 字段，Python/Java 逐字段断言 |
| P1-4 | 交付说明按 V1.3 重写；CI/后端测试范围说明见交付说明 §5 |
| 12-17 | 真实基线口径待 A 引擎合入后产出（当前引擎未在 main，数据已备好） |

### 验收对照（V1.3 附录 D 4.6）
| 完成标准 | 交付 |
|---|---|
| 每演示 POI ≥2 候选（同类、同城、开放覆盖、预筛 R1.1/R1.2） | 7×2=14，真实高德 POI，本地 CSV 复核周末开放 |
| 2–3 组震荡/必不收敛坏样本 | OSC-01/02 + REPAIR-03（3 组护栏反例） |
| 30–50 条样本回测脚本输出混淆矩阵草稿 | 42 条；`confusion_matrix_draft.json` 含 TP/FP/TN/FN/P/R/F1/Acc + Wilson 替换点 |
| 真实数据演示基线口径 | 12-17 交（待 A 4.4/4.5 合入）；本轮样本为契约结构可直接对拍 |

### 本地验证（2026-12-14）
```
python data/gen_phase4_data.py                         # 幂等 + self-assert: PASS
python data/phase4_backtest.py                         # 42 样本 PASS, 混淆矩阵 Acc=1.0
cd backend && mvn -B -ntp -Dtest=B46ReplayTest test    # 5/5 PASS
cd backend && mvn -B -ntp test                         # 全量无回归
CI: backend / data-backtest / frontend 三项全绿
```

### 数据真实性
- 候选 id/坐标取自 B-3.2 真实 Key 实测与阶段二快照；开放时段取自 `poi_open_period_v3.csv`（官网核实，PR#39 已入 V7 种子）。
- 石室圣心坐标标注为演示估算、仅人工降级建议；黄埔军校闭馆日来自 CSV 缺失行推导。
- 无 Key/密钥写入仓库、日志或 CI。

### 请 A/D 复核
- **A（阻塞确认 1 项）**：`_meta.rules.stateHashKeys` 的键序 `dayNo,orderNo,amapPoiId,requestedStartTime,transportMode` 是否与 `ConvergenceGuard` 实现一致？如不一致，我按 A 规范重算全部样本。另：6 个契约结构样本可否直接作 4.x 对拍用例。
- **D**：`trip.items`/`findings` 现为契约结构，可否直接转 `TripItemsUpdateReq` / `Finding` 进入 repair 端点？`eligibility` 是否需在 repair 前置校验中消费。

---

## 合并后补修（2026-12-15，本 PR 增量）

按《B-4.6 补修清单（PR #37 合并后收尾）》完成两项，基于最新 main `5a60332` 新建分支：

### 补修-1：候选库补 tags
- `data/tag_mapping.json`：新增 `categoryTags.temple_tower=[历史建筑,宗教]`（不改既有映射）。
- `data/replacement_candidates.json`：14 条候选各加 `tags` 字符串数组，来源策略 = `poiTags` 优先否则 `categoryTags`（museum_art→博物馆、historic_street→历史街区、garden_park→自然风光、temple_tower→历史建筑/宗教；石室圣心由 poiTags 命中同值）；自动可替换候选 tags 非空。
- `data/gen_phase4_data.py` / `data/phase4_backtest.py` / `B46ReplayTest.java`：tags 参数 + `_meta.tagsPolicy` + tags 校验（字符串数组/策略一致/非空），保留开放覆盖校验。
- **与 A 确认（限两文件）**：`ReplacementCandidateLibrary.java` 新增 `parseTags`（缺失/null/非数组/空 → `List.of()`）并读候选 tags；`ReplacementCandidateLibraryTest` 补 4 类取值与退化单测。未改 `RepairPlanner`/`RepairCandidate` 等其他代码。
- 交付说明 §2 补 tags schema 与取值策略。

### 补修-2：12-17 真实数据演示基线口径
- 新增 `docs/b-handover/B-4.6-演示基线口径.md`：用 main 真实 `ValidationEngine` + `RepairEngine`（+ `ScoringPolicy`/`ConvergenceGuard`）离线实跑，非参考模型。
- 新增 runner `B46BaselineRunner.java` + 测试壳 `B46BaselineRunnerTest.java`：本地快照 + 通勤 fixture，无 Key/网络/DB。
- 实跑 C02–C05：选定 **C03_LUNCH_SEGMENT** 为主场景——基线 `fail=1/wp=12/capped=12/score=88`，1 轮 `MOVE_TO_OPEN` 移至 15:00 → `fail=0/score=100`，**CONVERGED**；C05 收敛备选、C02/C04 为 `NO_ACTION` 护栏对照（accepted=false 说明见文档）。
- 文档含 7 个验收点，明确「39→92 仅示意、答辩只讲真实实测」与 D 4.3 未合入说明；关键数字已同步 D/C。

### 补修自检（2026-12-15）
```
python data/gen_phase4_data.py                                        # 幂等 PASS
python data/phase4_backtest.py                                        # 含 tags 校验，全 PASS
cd backend && mvn -B -ntp -Dtest=B46ReplayTest,ReplacementCandidateLibraryTest test   # 10/10 PASS
cd backend && mvn -B -ntp -Dtest=B46BaselineRunnerTest test           # 实跑 PASS（输出真实数字）
cd backend && mvn -B -ntp test                                        # 全量无回归
CI: 全绿
```
> 附注：stateHash 键序已与 main 上 `ConvergenceGuard.STATE_HASH_KEYS` 核对一致（dayNo,orderNo,amapPoiId,requestedStartTime,transportMode），原阻塞确认项关闭。
