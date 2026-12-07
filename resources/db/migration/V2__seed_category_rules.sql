-- =====================================================================
-- V2__seed_category_rules.sql —— POI 类别规则种子 v1.0.0（7 条）
-- 依据：技术方案 v2.4 §6.6；《D-阶段一交接》§4（已定稿，直接落库）
-- 匹配口径：amap_type_pattern 以 | 分隔多个匹配项，按顺序匹配高德 typecode 与 type
--   · 纯数字项：typecode 前缀匹配（1401 命中 140100）
--   · 文本项：type 路径包含匹配（博物馆 命中 科教文化服务;博物馆;博物馆）
--   多规则命中时：priority 降序；同优先级取匹配项更长者；仍相同取 id 小者
-- =====================================================================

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