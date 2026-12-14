-- ---------------------------------------------------------------
-- V8（补充 2）：修正任务并发幂等的数据库级保证
--
-- 【问题】RepairJobService 的判定链是「先查幂等 → 再建任务」，
-- 多个请求并发时会同时通过查询、各自建 job，同一 run 被修正多次。
-- 实测 6 线程并发提交产生了 6 个不同的 job。
--
-- 【修法】对 type='REPAIR' 加唯一索引，让数据库做最终裁决；
-- 第二个 INSERT 撞唯一冲突后，Service 捕获并读回已存在的 job。
--
-- 【为什么只约束 REPAIR】
-- VALIDATE 的 input_hash 是内容哈希，同一行程反复校验会产生同样的哈希
-- （已有 10 秒幂等 + 409 保护）。库里历史数据本来就存在重复，
-- 给 VALIDATE 建唯一索引会直接失败，也不是业务需要的语义。
--
-- MySQL 不支持部分索引，这里用「生成列 + 唯一索引」实现只约束 REPAIR：
--   repair_uk = CONCAT(trip_id, ':', input_hash) 当 type='REPAIR'，否则 NULL
-- MySQL 的唯一索引允许多个 NULL，因此 VALIDATE 行互不影响。
-- ---------------------------------------------------------------

ALTER TABLE validation_job
    ADD COLUMN repair_uk VARCHAR(96)
        GENERATED ALWAYS AS (
            CASE WHEN type = 'REPAIR' THEN CONCAT(trip_id, ':', input_hash) END
        ) STORED COMMENT '仅为 REPAIR 任务生成唯一键，用于并发幂等';

CREATE UNIQUE INDEX uk_validation_job_repair
    ON validation_job (repair_uk);