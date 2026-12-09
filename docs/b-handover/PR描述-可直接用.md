## 背景

B（陈俊铭）阶段一交付：按《编码实施计划 V1.0》完成 T1.10 / T1.11 / T1.12 及配合 T1.7 的类别规则数据。

## 改动内容

### 1. POI 数据核实（T1.12）
- `data/poi_knowledge_核实稿.csv`：7 个演示 POI 的开放时间、闭馆日、票价，含 source + checked_at + 真实 amap_poi_id
- `data/poi_open_period_核实稿.csv`：按 weekday 展开的开放时段
- `data/核实来源与依据.md`：逐条来源与关键事实
- 修正原模板错误：陈家祠实际是**周二闭馆**（原模板写周一），已在核实稿中改正

### 2. 外部依赖连通性验证（T1.10 + T1.11）
- `amap_connectivity.py` / `amap_connectivity_result.json`：高德 POI 搜索、路径规划、7 个 POI typecode 核实全部 PASS
- `llm_connectivity.py` / `llm_connectivity_result.json`：DeepSeek 偏好解析 PASS（1476.6ms，输出 pace/budget/tags 合规）
- `docs/b-handover/外部依赖连通性记录.md`：配额/QPS/时延记录归档
- **重要发现**：高德个人 Key 实测约 3 QPS，连续请求第 4 次触发限流；脚本已加 0.4s 间隔 + 退避重试。阶段三做缓存/限流时需考虑

### 3. 配合 T1.7 的类别规则数据
- `docs/b-handover/类别规则种子数据-给D.md`：7 条类别规则 + 参考 SQL，供 D 写 Flyway 种子

### 4. 需 A/D 确认的问题
- `docs/b-handover/POI类别匹配实测核对-给D和A.md`：广州塔、白云山、沙面、永庆坊 4 个 POI 的高德 typecode 按现行规则匹配不上预期类别，会掉进 unknown_fallback。建议用 amap_poi_id 精确匹配覆盖，不按名称硬编码

### 5. 其它
- `docs/b-handover/给组长的进度汇报.md`：进度汇报存档
- `docs/data-screenshots/截图清单-照着做.md`：官网截图操作清单

## 测试

- 高德连通性脚本：POI 搜索 PASS（196ms）、路径规划 PASS（81ms）、typecode 核实 7/7 PASS
- 大模型连通性脚本：DeepSeek deepseek-flash 偏好解析 PASS（1476.6ms，严格 JSON）
- 两个脚本均仅用 Python 标准库，Key 通过环境变量传入，不入库

## 备注

- CI 会自动跑后端 mvn test + 前端 pnpm build/test，本 PR 只新增 data/ 与 docs/ 文件，不影响编译
- 官网截图存档为加分项，待补（不影响本 PR 验收）
