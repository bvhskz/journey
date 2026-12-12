## B · 阶段三 B-3.2 —— 数据与样本（PR #23 复审整改）

> 任务书 `B-3.2-数据与样本.md` 未随总材料同步，按编码计划 §4、详设 §3/§8、契约 v3 与 PR #23 组长 review 还原。
> 本轮为**数据交付，不含 Java 生产代码**（AmapMapAdapter 属 B-3.6，缓存限流装饰属 D-3.7）。

### 第二次复审整改（2026-12-12，标注样本 P0）

组长同日 09:45 review 后按引擎公式重算全部 R2.1/R2.2 case，已 push：

- R2.1：全部统一 `WALKING`，`trip.transportMode` 与 `item.transportMode` 对齐，`actualCommuteMin` 取 phase3 步行实测，evidence 显式带 `actualMode`/`actualLeg`。
- R2.2：earliest 不再写死 `10:40`，按引擎逐项累积公式重算为 `11:11` = 09:00 + origin通勤32 + buffer10 + item1.duration60 + item1→item2通勤19 + buffer10；evidence 显式带 `earliestStartTime` 与逐段链，A/D 可复现。
- expected 更新：L29/L30/L31（11:30/11:11/12:00）PASS，L32/L33/L34（11:00/10:30/11:10）FAIL；脚本内置边界断言。

### 第一轮整改（针对 REQUEST CHANGES）

1. **P0-1 标注样本**：新增 `data/labeled_samples.json`，36 条，字段 `caseId/trip/items/expected[]/source/annotator/labeledAt` 齐全；覆盖 R1.1/R1.2/R2.1/R2.2 正例、反例、N/A、UNKNOWN；不复用阶段二 C01–C13。
2. **P0-2 R1.1 口径**：`name_normalization_samples.json` 改为字符级 Jaro-Winkler（窗口 `max(len)//2-1`、prefix≤4、scaling 0.1、boost threshold 0）；N04=0.751、N08=0.758、N09=0.894 与组长复算一致；补 4 组真实边界样本、候选 `amapPoiId`/`cityName` 与 Top3 证据。
3. **P1-1 开放时段**：新增 `data/poi_open_period_v3.csv`，新增 10 POI 共 67 行；周一闭馆的广东美术馆/黄埔军校旧址/广州艺术博物院不写 weekday=1 行；来源与核实日期齐全。
4. **P1-2 价格**：未核实价格的 3 条留空（DB null）；`0/0` 仅用于已核实免费；余荫山房按官网 18/18；每条来源附价格依据与日期。
5. **P1-3 文本样例**：`Preferences.tags` 改中文用户标签（`园林`/`博物馆`/`美食`），英文类别键映射由 C/D 处理；归一化样本补 Top3 与候选 ID/城市。
6. **P2 缓存**：`cache_policy.json` 用组长附件统一版；6 个规范前缀 × 8 条策略；route 三条带 `mode`，weather 带 `date`，around 带 `keyword_norm`。

### 交付内容

1. `data/poi_knowledge_25条.csv` —— 25 条（阶段二 15 + 新增 10），高德实测 ID/坐标/typecode；价格口径已整改。
2. `data/poi_open_period_v3.csv` —— 新增 10 POI 周时段，闭馆日不写行。
3. `data/connectivity/phase3_amap_samples.json` / `phase3_commute_samples.json` —— 高德实测原始投影（POI 10 条 + 路径 8 段），Key 已脱敏。
4. `data/name_normalization_samples.json` —— 14 组 Jaro-Winkler 样本 + 边界 + Top3 + 城市不一致 + 搜索失败。
5. `data/labeled_samples.json` —— 36 条联网规则标注样本。
6. `data/cache_policy.json` —— 6 前缀 × 8 策略，两层 TTL + 负缓存 30min + 3 QPS。
7. `data/phase3_text_samples.json` —— 偏好解析/生成候选/粘贴导入样例，中文 tags。
8. `data/gen_phase3_data.py` —— 一键复算脚本，含 JW 复算断言。

### 关键口径

- **归一化**：全角空格→半角、压缩空白、去首尾、小写（与 `NameUtil` 一致）。
- **相似度**：Jaro-Winkler，阈值 `0.6`；城市不一致 R1.2 WARN；外部失败 R1.1 UNKNOWN（禁止空列表冒充）。
- **标注样本**：每条含 `caseId/trip/items/expected[]/source/annotator/labeledAt`；`level` 使用契约大写枚举 PASS/WARN/FAIL/UNKNOWN/NA。
- **缓存前缀**：仅 `search/around/poi/route/weather/regeo`；route 的模式放键内；types 去重升序；坐标 6 位；TRANSIT 必带 city。
- **粘贴语法**：每行 `Day N：A → B → C`；`(09:30)` 请求时刻、`[声明通勤 25 分钟]` declaredCommuteMin；无法识别行 → 42201「第 N 行：无法识别字段 X」。请 D-3.4 确认，C-3.3 mock 用同一份样例。

### 自检

- ✅ 25 行全 14 列、ID 无重复、阶段二 15 条未改
- ✅ 开放时段 67 行、闭馆日不写行；未核实价格留空；`0/0` 有来源
- ✅ 6 份 JSON 可解析；JW 复算与组长一致；标注样本 36 条四类规则全覆盖
- ✅ 缓存前缀仅六个；文本 tags 中文；Key 未写入任何文件；交付文件 LF
- ✅ 生成脚本重跑无差异；未触碰 Java/前端生产代码；CI 绿、分支 clean

### 待确认

- B-3.6 AmapMapAdapter 实现、D-3.7 缓存接线为后续任务。
- 通勤实测 TRANSIT 用 driving 近似，作 R2.1 基准非最终真值。
