# POI 类别规则匹配 · 高德实测核对（B → D / A）

> 实测时间：2026-12-08 22:49　｜　Key：高德 Web服务（32位，已验证可用）
> 依据：D-阶段一交接 §4「匹配口径」与「种子数据」；高德开放平台 v3/place/text 实际返回。
> 原始证据：`data/connectivity/amap_connectivity_result.json`

## 1. 结论先行

7 个演示 POI 的高德真实 typecode/type 拿到了。对照现行 7 条类别规则的匹配口径，**只有 3 个能命中预期类别，4 个会掉进 `unknown_fallback`**（产生 `UNKNOWN_CATEGORY` warn、扣 2 分）。这 4 个正是 D 交接文档 §4 预警过的泛化 typecode 情况。

**按 D 交接的口径：只调整 pattern 或 poi_knowledge 覆盖，不按 POI 名称在 Java 里硬编码。** 下面给出具体建议，请 A/D 决策后落代码/SQL。

## 2. 实测数据与匹配对照

| POI | 高德 ID | 真实 typecode | 真实 type | 期望类别 | 现行规则能否命中 | 判定 |
|---|---|---|---|---|---|---|
| 陈家祠 | B00140B59N | 140100 | 科教文化服务;博物馆;博物馆 | museum_art | ✅ `1401` 前缀命中 | PASS |
| 广东省博物馆 | B00140U6L3 | 140100 | 科教文化服务;博物馆;博物馆 | museum_art | ✅ `1401` 前缀命中 | PASS |
| 南越王博物院 | B00140USZS | 140100 | 科教文化服务;博物馆;博物馆 | museum_art | ✅ `1401` 前缀命中 | PASS |
| 广州塔 | B00140WBI1 | 110202 | 风景名胜;风景名胜;国家级景点 | temple_tower | ❌ `110205/110206/110207` 均不匹配；type 不含"塔" | **MISS** |
| 白云山 | B0014014AD | 110202 | 风景名胜;风景名胜;国家级景点 | garden_park | ❌ `1101` 前缀不匹配（110202 不是 1101 开头）；type 不含"公园" | **MISS** |
| 沙面 | B0FFHOSSGH | 190700 | 地名地址信息;热点地名;热点地名 | historic_street | ❌ 文本项均不命中；数字项无 | **MISS** |
| 永庆坊 | B0IUPDSJHU | 110200 | 风景名胜;风景名胜;风景名胜 | historic_street | ❌ 文本项均不命中 | **MISS**（正是交接文档提到的 110200）|

## 3. 为什么陈家祠一开始搜错了

用关键词「陈家祠」搜索，高德首结果是 **地铁站**（`BV10015239`, typecode=150500），不是景点。必须用精确名「广东民间工艺博物馆」才拿到真 POI（`B00140B59N`, typecode=140100）。

**给 A/D 的提示**：`PoiValidationService` 做名称归一化 + 检索时，要注意过滤配套 POI（地铁站 1505xx、售票处 0703xx、停车场 1509xx、广场 1101xx），只取主体 POI。脚本 `amap_connectivity.py` 里已经实现了这个过滤逻辑（优先取 typecode 以 14/11/19 开头的结果），可直接参考。

## 4. 修正建议（三选一，请 A/D 拍板）

### 方案 A：调整 `amap_type_pattern`（推荐，改动最小）

给相应规则的数字/文本项补充实测到的 typecode：

| 规则 | 现在 | 建议增加 | 效果 |
|---|---|---|---|
| temple_tower | `110205\|110206\|110207\|寺庙\|...\|塔` | 增加文本项 **`国家级景点`**？—— ⚠️ 慎重，会把所有国家级景点都归成塔 | 不建议 |
| garden_park | `1101\|公园\|园林\|...` | 增加 **`110202`**？—— ⚠️ 同样会把所有风景名胜归成公园 | 不建议 |
| historic_street | `特色街区\|历史街区\|古镇\|老街\|文化街区` | 增加 `190700`、`110200` | 能救沙面/永庆坊，但 `110200` 太泛 |

**问题**：`110202`（国家级景点）同时命中广州塔和白云山，`110200`（风景名胜）命中永庆坊——**用 typecode 根本区分不了广州塔和白云山**。所以纯改 pattern 会误判。

### 方案 B：用 `poi_knowledge` 覆盖（推荐 ✅）

D 交接 §4 明确写：`poi_knowledge.duration_override_min / environment_override` 存在时优先于类别规则。演示 POI 已在知识库里，**为这 4 个点补上"类别规则覆盖"字段**即可：

| POI | 高德 ID | 期望类别 | 建议 |
|---|---|---|---|
| 广州塔 | B00140WBI1 | temple_tower | 知识库按 `amap_poi_id` 精确匹配，直接指定 category_rule_key=temple_tower |
| 白云山 | B0014014AD | garden_park | 同上，指定 garden_park |
| 沙面 | B0FFHOSSGH | historic_street | 同上，指定 historic_street |
| 永庆坊 | B0IUPDSJHU | historic_street | 同上，指定 historic_street |

**做法**：`PoiValidationService` 匹配类别时，先用 `amap_poi_id` 查 `poi_knowledge`，命中则用其 `category_rule_key`；查不到再走 pattern 规则。这样：
- 7 个演示 POI 全部拿到正确类别和 90/180 分钟时长；
- 非演示 POI 仍走 pattern + `unknown_fallback`；
- **不按 POI 名称硬编码**，用的是高德 ID，符合交接口径。

⚠️ 注意：这需要 `poi_knowledge` 表有 `category_rule_key` 字段（详设 §7 字段字典里目前没有该列，只有 duration/environment 覆盖）。若表结构不能加列，可退而求其次：给这 4 个点配 `duration_override_min` + `environment_override` 保证时长/环境正确，类别落 `unknown_fallback` 并在报告里标注为已知演示数据例外。

### 方案 C：微调 pattern + 提高特定规则优先级（备选）

给 temple_tower 加 `110202`、garden_park 加 `1101|110202`，靠 priority 区分——但两者 typecode 完全相同，无法区分。**不推荐**。

## 5. 我的建议

走 **方案 B**：`amap_poi_id` 精确匹配优先。这是最干净、可扩展、且不违背"不按名称硬编码"的做法。请 A 定规则、D 改 `PoiValidationService`（阶段三接线时做，阶段一只需把这份核对结论归档）。

阶段一验收只需证明"高德能调通"，这部分已经 PASS；类别匹配是阶段三联网规则的事，本核对提前把坑标出来，避免到时候返工。

## 6. 归档数据

- 完整 JSON（含每个 POI 的 id/typecode/type/时延）：`data/connectivity/amap_connectivity_result.json`
- 已回填 amap_poi_id 的知识库 CSV：`data/poi_knowledge_核实稿.csv`
- QPS 实测：连续请求约第 4 次触发 `CUQPS_HAS_EXCEEDED_THE_LIMIT`，加 0.4s 间隔后稳定。说明个人 Key QPS 配额很低（约 3 次/秒），**阶段三务必做限流**（配置项 `external.*.rate-limit`）。
