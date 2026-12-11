## B · 阶段三 B-3.2 —— 数据与样本（POI 补至 25 条 + 归一化样本 + 缓存参数 + 文本样例）

> 任务书 `B-3.2-数据与样本.md` 未随总材料同步，按编码计划 §4 阶段三与契约 v3 / 域接口还原口径。
> 本轮为**数据交付，不含 Java 生产代码**（AmapMapAdapter 实现属 B-3.6，缓存限流装饰属 D-3.7）。

### 交付内容

1. **`data/poi_knowledge_25条.csv`** — 25 条（阶段二 15 + 新增 10），新增 POI 用真实高德 Key 实测 `amap_poi_id` / 坐标 / typecode，类别按 V2 类别规则映射；无可核实价格一律 0/0（不伪造）。
2. **`data/connectivity/phase3_amap_samples.json` / `phase3_commute_samples.json`** — 高德实测原始投影（POI 10 条 + 路径 8 段，walking/driving），Key 已脱敏。
3. **`data/name_normalization_samples.json`** — R1.1/R1.2 样本：10 组归一化/相似度（含 0.60 边界值）+ 城市不一致 WARN + 搜索失败 UNKNOWN；归一化口径与 main 的 `NameUtil.normalize` 逐字一致，阈值 0.6。
4. **`data/cache_policy.json`** — 8 类缓存前缀 + L1/L2 两层 TTL（1–24h）+ 负缓存 30min + 3 QPS，供 D-3.7 接线。
5. **`data/phase3_text_samples.json`** — 偏好解析 3 例、生成候选越权字段、粘贴导入合法/带选项/非法行/超 10 项四类样例；供 C-3.3 mock 与 D-3.4 解析器对齐。
6. **`data/gen_phase3_data.py`** — 可复算脚本（重跑无 diff）。

### 关键口径

- **归一化**：全角空格→半角、压缩空白、去首尾、小写（与 `NameUtil` 一致）。
- **相似度**：归一化后 token Jaccard + 编辑距离混合，≥0.6 PASS / <0.6 FAIL；城市不一致 R1.2 WARN；外部失败 R1.1 UNKNOWN（禁止空列表冒充）。R1 规则尚未合并，样本自带口径供 A 实现时标定。
- **粘贴语法提案**：每行 `Day N：A → B → C`；`(09:30)` 请求时刻、`[声明通勤 25 分钟]` declaredCommuteMin；无法识别行 → 42201「第 N 行：无法识别字段 X」。C 的 review 点名 12-12 前与 D 对齐，本文件即基准。

### 自检

- ✅ 25 行全 14 列、amap_poi_id 无重复；10 个新增 POI 高德 `status=OK`
- ✅ 5 份 JSON 全部可解析；归一化样本覆盖 pass/fail/边界/城市不一致/搜索失败
- ✅ Key 未写入任何文件（全文件扫描无完整 Key 片段）；所有交付文件 LF 换行
- ✅ 生成脚本重跑无差异；未触碰 Java / 前端生产代码

### 待确认

- B-3.6 AmapMapAdapter 实现、D-3.7 缓存接线为后续任务，本轮只提供数据侧输入。
- 通勤实测 TRANSIT 用 driving 近似（公交详尽参数需额外 key 权限），作 R2.1 声明对比基准，非最终通勤真值。
