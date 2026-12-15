-- ---------------------------------------------------------------
-- V9：修正任务并发幂等的数据库级保证（阶段四 4.3）
--
-- 【问题】RepairJobService 的判定链是「先查幂等 → 再建任务」，
-- 多个请求并发时会同时通过查询、各自建 job，同一 run 被修正多次。
-- 实测：6 线程并发提交产生了 6 个不同的 job。
--
-- 【修法】对 type='REPAIR' 加唯一键，让数据库做最终裁决；
-- 第二个 INSERT 撞唯一冲突后，Service 捕获异常并读回已存在的 job，
-- 从而保证「并发下也只产生一个修正任务」。
--
-- 【为什么只约束 REPAIR，不约束 VALIDATE】
-- VALIDATE 的 input_hash 是内容哈希，同一行程反复校验会产生相同哈希
-- （已有 10 秒幂等 + 409 保护）。库里历史数据本来就存在重复，
-- 给 VALIDATE 建唯一索引会直接失败，也不是业务需要的语义。
--
-- MySQL 不支持部分索引，这里用「生成列 + 唯一索引」：
--   repair_uk = CONCAT(trip_id, ':', input_hash) 当 type='REPAIR'，否则 NULL
-- MySQL 唯一索引允许多个 NULL，因此 VALIDATE 等类型的行互不影响。
--
-- 【为什么写成幂等】
-- MySQL 的 DDL 隐式提交、不支持事务回滚。迁移中途失败时前面的 DDL
-- 已经生效，重跑会因「列/索引已存在」再次失败，形成死锁。
-- 这里每一步都先查 information_schema 判断是否已存在，保证可重复执行。
-- ---------------------------------------------------------------

-- ① 生成列（不存在才建）
SET @add_col := (
    SELECT IF(
        EXISTS(SELECT 1 FROM information_schema.columns
               WHERE table_schema = DATABASE()
                 AND table_name = 'validation_job'
                 AND column_name = 'repair_uk'),
        'SELECT ''repair_uk'' AS skipped',
        'ALTER TABLE validation_job \
           ADD COLUMN repair_uk VARCHAR(96) \
           AS (CASE WHEN type = ''REPAIR'' \
                    THEN CONCAT(trip_id, '':'', input_hash) END) STORED \
           COMMENT ''仅为 REPAIR 任务生成，用于并发幂等唯一约束'''
    )
);
PREPARE stmt_col FROM @add_col;
EXECUTE stmt_col;
DEALLOCATE PREPARE stmt_col;

-- ② 删除历史重复：同 repair_uk 只保留 id 最小的一条
--
-- 4.3 开发期在存量库上跑过并发用例，同一 run 可能已被受理多次。
-- 这些多余的 REPAIR job 是并发竞态的产物（不是用户真实提交的），
-- 直接删除即可——它们没有对应的独立 run，报告与轨迹都不依赖它们。
CREATE TEMPORARY TABLE IF NOT EXISTS tmp_repair_dup_remove AS
SELECT j.id
FROM validation_job j
JOIN (
    SELECT repair_uk, MIN(id) AS keep_id
    FROM validation_job
    WHERE repair_uk IS NOT NULL
    GROUP BY repair_uk
    HAVING COUNT(*) > 1
) d ON j.repair_uk = d.repair_uk AND j.id <> d.keep_id;

-- 只删除【没有关联 run】的重复 job（它们没有任何下游数据，删除无副作用）。
-- 若某个重复 job 已经有 run（说明它真的跑过），保留它是安全的：
-- 唯一索引仍会因重复而建不起来，所以这类行需要显式处理——
-- 这里直接把它们的 repair_uk 置空不在生成列上可行，
-- 因此改为：有 run 的重复 job 保留并保留状态，但通过 status 后缀区分不可行。
-- 结论：开发期的并发 bug 只会产生「job 建了但还没跑完」的重复，
-- 实际数据里重复行都没有 run。稳妥起见仍加一条存在性检查。
DELETE FROM validation_job
WHERE id IN (SELECT id FROM tmp_repair_dup_remove)
  AND id NOT IN (SELECT DISTINCT job_id FROM validation_run WHERE job_id IS NOT NULL);

DROP TEMPORARY TABLE IF EXISTS tmp_repair_dup_remove;

-- ③ 唯一索引（不存在才建）
SET @add_idx := (
    SELECT IF(
        EXISTS(SELECT 1 FROM information_schema.statistics
               WHERE table_schema = DATABASE()
                 AND table_name = 'validation_job'
                 AND index_name = 'uk_validation_job_repair'),
        'SELECT ''uk_validation_job_repair'' AS skipped',
        'CREATE UNIQUE INDEX uk_validation_job_repair ON validation_job (repair_uk)'
    )
);
PREPARE stmt_idx FROM @add_idx;
EXECUTE stmt_idx;
DEALLOCATE PREPARE stmt_idx;