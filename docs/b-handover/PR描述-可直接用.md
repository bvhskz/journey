## 背景

B（陈俊铭）阶段一交付：按《编码实施计划 V1.0》完成 T1.10 / T1.11 / T1.12 及配合 T1.7 的类别规则数据。

## 改动内容

### 1. POI 数据核实（T1.12）
- `data/poi_knowledge_核实稿.csv`：7 个演示 POI 的开放时间、闭馆日、票价，含 source + checked_at + 真实 amap_poi_id
- `data/poi_open_period_核实稿.csv`：按 weekday 展开的开放时段
- `data/核实来源与依据.md`：逐条来源与关键事实
- 修正原模板错误：陈家祠实际是**周二闭馆**（原模板写周一），已在核实稿中改正

### 2. 外部依赖连通性验证（T1.10 + T1.11）
- `data/connectivity/amap_connectivity.py` / `amap_connectivity_result.json`：高德 POI 搜索、路径规划、7 个 POI typecode 核实全部 PASS
- `data/connectivity/llm_connectivity.py` / `llm_connectivity_result.json`：DeepSeek 偏好解析 PASS（998.0ms，输出符合 openapi.yaml 契约：pace 枚举 + 扁平 budgetMin/Max + degraded）
- `docs/b-handover/外部依赖连通性记录.md`：配额/QPS/时延记录归档
- **重要发现**：高德个人 Key 实测约 3 QPS，连续请求第 4 次触发限流；脚本已加 0.4s 间隔 + 退避重试。阶段三做缓存/限流时需考虑

### 3. 配合 T1.7 的类别规则数据
- `docs/b-handover/类别规则种子数据-给D.md`：7 条类别规则 + 参考 SQL，供 D 写 Flyway 种子
- `docs/b-handover/POI类别匹配实测核对-给D和A.md`：广州塔、白云山、沙面、永庆坊 4 个 POI 的高德 typecode 按现行规则匹配不上预期类别
- **A/D 已确认（2026-12-09）**：采纳“知识库按 amap_poi_id 精确覆盖类别”方案；B 无需返工，D 在阶段二 M3 前新增 `poi_knowledge.category_rule_key` 并接入，A 同步详设口径与测试

### 4. 评审修正（B-01 ~ B-04）
- 移除文档中的 Key 前缀；两个连通性脚本不再打印 Key 前缀
- 数据文件、脚本与结果统一移到仓库根 `data/` 与 `data/connectivity/`，不再放进 `backend/src/main/resources`
- 大模型 prompt / `normalize()` / fallback 全部改为 `openapi.yaml` 契约结构（`EASY/STANDARD/COMPACT` + 扁平 `budgetMin/budgetMax` + `degraded`）
- 更新 `核实来源与依据.md`、进度汇报、提交与 PR 操作指引中的过期表述

### 5. 其它
- `docs/b-handover/给组长的进度汇报.md`：进度汇报存档
- `docs/data-screenshots/截图清单-照着做.md`：官网截图操作清单

## 测试与证据

- 高德连通性脚本：POI 搜索 PASS（提交结果 196ms，A 复跑 406ms）、路径规划 PASS（81ms，复跑 106ms）、typecode 核实 7/7 PASS（7 个 ID/typecode 与复跑一致）
- 大模型连通性脚本：DeepSeek `deepseek-flash` 偏好解析 PASS（998ms / 390 tokens；A 复跑 511ms / 253 tokens），输出 `{"pace":"EASY","budgetMin":500,"budgetMax":800,"tags":["museum","history"],"degraded":false}`
- 失败退模板：无效 Key + 不可达端点 → `pass=false`，返回 `STANDARD / 0 / 5000 / degraded=true`
- CSV 结构：7 行 POI、46 行开放时段，`source`/`checked_at` 齐全，无“待核实-原型预置”残留
- 两个脚本仅用 Python 标准库；Key 通过本机环境变量传入，不入库、不打印前缀

## 验收状态

A 复验通过（2026-12-09）：B-01 ~ B-04 已修复，PR #7 可合并。

以下非阻塞项转入阶段二跟踪：节假日闭馆日、官网截图（confidence 升 HIGH）、弱来源替换、南越王展区口径、永庆坊内部展馆建模。
