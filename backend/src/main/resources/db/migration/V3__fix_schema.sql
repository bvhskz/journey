-- =====================================================================
-- V3__fix_schema.sql —— 按首轮评审意见修正 schema 偏差
-- 依据：技术方案 v2.4 §6.5（confidence 为 varchar(16)）；
--       详设要求 poi_open_period 支持午休分段与季节性调整
-- 说明：不修改 V1__init.sql（已执行迁移不可变更，否则 Flyway checksum 校验失败）
-- =====================================================================

-- ---------------------------------------------------------------
-- 1. poi_knowledge.confidence：DECIMAL(3,2) -> VARCHAR(16)
--    数据种子中填写的是 HIGH / MEDIUM / LOW，原数值列无法存储。
-- ---------------------------------------------------------------
ALTER TABLE poi_knowledge
    MODIFY COLUMN confidence VARCHAR(16) NULL COMMENT '置信度 HIGH/MEDIUM/LOW';

-- ---------------------------------------------------------------
-- 2. poi_open_period：(poi_knowledge_id, weekday) 唯一键 -> 普通索引
--    同一天可能存在多段开放时段（如 09:00-12:00 与 14:00-17:00 午休分段），
--    唯一键会阻止此类数据写入。
-- ---------------------------------------------------------------
ALTER TABLE poi_open_period
    DROP INDEX uk_open_period_poi_weekday;

ALTER TABLE poi_open_period
    ADD INDEX idx_open_period_poi_weekday (poi_knowledge_id, weekday);

-- ---------------------------------------------------------------
-- 3. 与 v2.4 DDL 的字段长度偏差对齐（仅放宽长度，不收紧非空约束，
--    以免与后续种子数据冲突）
-- ---------------------------------------------------------------
ALTER TABLE poi_knowledge
    MODIFY COLUMN name VARCHAR(255) NOT NULL COMMENT 'POI 名称';

ALTER TABLE poi_cache
    MODIFY COLUMN name VARCHAR(255) NOT NULL COMMENT '名称';