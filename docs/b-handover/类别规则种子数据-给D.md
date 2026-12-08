# 7 条类别规则种子数据（B → D）

> 用途：D 据此写 `backend/src/main/resources/db/migration/V2__seed_category_rules.sql`（T1.7）。
> 依据：D-阶段一交接 §4「七条类别规则（已定稿）」；技术方案 v2.4 §6.6。
> ruleset_version = 1.0.0，updated_at = 2026-12-07 00:00:00。

## 数据（7 行，可直接抄进 INSERT）

| id | rule_key | amap_type_pattern | duration_min | environment | priority | fallback_duration_min | source | ruleset_version |
|---:|---|---|---:|---|---:|---:|---|---|
| 1 | museum_art | `1401\|1402\|1404\|博物馆\|美术馆\|展览馆` | 120 | INDOOR | 100 | 90 | CONFIG | 1.0.0 |
| 2 | garden_park | `1101\|公园\|园林\|植物园\|动物园` | 90 | OUTDOOR | 80 | 90 | CONFIG | 1.0.0 |
| 3 | historic_street | `特色街区\|历史街区\|古镇\|老街\|文化街区` | 90 | OUTDOOR | 80 | 90 | CONFIG | 1.0.0 |
| 4 | temple_tower | `110205\|110206\|110207\|寺庙\|道观\|教堂\|回教寺\|塔` | 45 | OUTDOOR | 70 | 90 | CONFIG | 1.0.0 |
| 5 | commercial_street | `061000\|061001\|特色商业街\|步行街\|商业街\|夜市` | 60 | OUTDOOR | 60 | 90 | CONFIG | 1.0.0 |
| 6 | restaurant | `05\|餐饮服务\|餐厅\|咖啡厅\|茶艺馆` | 60 | INDOOR | 50 | 90 | CONFIG | 1.0.0 |
| 7 | unknown_fallback | 空字符串 `''` | 90 | UNKNOWN | 0 | 90 | CONFIG | 1.0.0 |

## 参考 SQL（D 可直接用）

```sql
INSERT INTO poi_category_rule
  (id, rule_key, amap_type_pattern, duration_min, environment, priority,
   fallback_duration_min, source, updated_at, ruleset_version)
VALUES
  (1, 'museum_art',        '1401|1402|1404|博物馆|美术馆|展览馆',             120, 'INDOOR',   100, 90, 'CONFIG', '2026-12-07 00:00:00', '1.0.0'),
  (2, 'garden_park',       '1101|公园|园林|植物园|动物园',                     90, 'OUTDOOR',   80, 90, 'CONFIG', '2026-12-07 00:00:00', '1.0.0'),
  (3, 'historic_street',   '特色街区|历史街区|古镇|老街|文化街区',             90, 'OUTDOOR',   80, 90, 'CONFIG', '2026-12-07 00:00:00', '1.0.0'),
  (4, 'temple_tower',      '110205|110206|110207|寺庙|道观|教堂|回教寺|塔',    45, 'OUTDOOR',   70, 90, 'CONFIG', '2026-12-07 00:00:00', '1.0.0'),
  (5, 'commercial_street', '061000|061001|特色商业街|步行街|商业街|夜市',      60, 'OUTDOOR',   60, 90, 'CONFIG', '2026-12-07 00:00:00', '1.0.0'),
  (6, 'restaurant',        '05|餐饮服务|餐厅|咖啡厅|茶艺馆',                   60, 'INDOOR',    50, 90, 'CONFIG', '2026-12-07 00:00:00', '1.0.0'),
  (7, 'unknown_fallback',  '',                                                 90, 'UNKNOWN',    0, 90, 'CONFIG', '2026-12-07 00:00:00', '1.0.0');
```

## 匹配口径（供 D 实现时对照，B 不写 Java 代码）

- `amap_type_pattern` 用 `|` 分隔多个匹配项，按顺序匹配高德返回的 `typecode` 与 `type`：
  - **纯数字项**：`typecode` 前缀匹配（如 `1401` 命中 `140100`）。
  - **文本项**：`type` 路径包含匹配（如 `博物馆` 命中 `科教文化服务;博物馆;博物馆`）。
- 多条命中时：`priority` 降序 → 同优先级取匹配项更长者 → 仍相同取 `id` 小者。
- 全部未命中：`categoryRuleId=null`、`durationSource=fallback_rule`、时长 90、环境 `UNKNOWN`，并产生 `UNKNOWN_CATEGORY` warn（扣 2，受评分封顶约束）。
- `poi_knowledge.duration_override_min` / `environment_override` **优先于**类别规则。演示数据已预置：陈家祠 60、广州塔 90/INDOOR、白云山 180。
- `unknown_fallback` 行只作兜底**配置来源**；运行时未命中要写 `categoryRuleId=null`，**不要把该行 id 当作命中规则**。
- 规则变更必须提升 `rulesetVersion` 并生成新 `configHash`；历史报告只读旧快照，不回算。

## 演示 POI 期望类别（用于核对匹配结果）

| POI | 期望 rule_key |
|---|---|
| 陈家祠 / 广东省博物馆 / 南越王博物院 | museum_art |
| 广州塔 | temple_tower |
| 沙面 / 永庆坊 | historic_street |
| 白云山 | garden_park |

> 实测提醒：广州塔、沙面、永庆坊的高德 `typecode/type` 可能返回泛化的 `110200`。若发生，只调整 pattern 或 `poi_knowledge` 覆盖，**不要在 Java 里按 POI 名称硬编码**。
