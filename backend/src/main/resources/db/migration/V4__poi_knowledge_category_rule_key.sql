-- ---------------------------------------------------------------
-- V4：poi_knowledge 补 category_rule_key 列（2.7 引擎类别匹配需要）
--
-- 背景：B 的 2.2/2.6 CSV 已带 category_rule_key，但 V1 建表时没有该列。
--       引擎的 ScheduleEngine.resolveCategory 优先按类别键匹配，
--       缺列会导致只能靠 amap_type_pattern 兜底。
--
-- 口径：与 B 的 poi_knowledge_*.csv 保持一致；NULL 表示该 POI 未归类，
--       引擎会退化为按高德 type/typecode 匹配，再不行走 fallback。
-- ---------------------------------------------------------------

ALTER TABLE poi_knowledge
    ADD COLUMN category_rule_key VARCHAR (64) NULL COMMENT '类别规则键，对应 poi_category_rule.rule_key' AFTER city;

CREATE INDEX idx_knowledge_rule_key ON poi_knowledge (category_rule_key);