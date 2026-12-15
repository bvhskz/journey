-- ---------------------------------------------------------------
-- V8：阶段四 4.3 修正任务链 —— repair_trace 补列
--
-- 契约 v4.0.0 的 RepairTraceEntry 需要两个当前表中没有的信息：
--
-- 1) reason：动作说明 / 未接受原因（<=500）。
--    不要在报告组装时从旧 run 的 finding suggestion 派生——修正后旧项
--    可能已不存在，会丢信息。引擎的 RepairTrace.reason 是人类可读描述
--    （如「旧名 → 新名（相似度 0.92）」「字典序未严格改善，回滚」），原样落库。
--
-- 2) target_day_no / target_order_no：契约的 targetItem{dayNo,orderNo} 是
--    【修正前坐标】。现有 target_item_id 无法稳定还原：修正会新建 run，
--    旧 item 可能被替换或删除，join 当前 trip_item 会得到错误或空值。
--    故落库时按动作执行前的项坐标直接写入，报告读取只用这两列。
--    注意 REOPTIMIZE_ROUTE 是日级动作，targetItem 为 {dayNo, 0}。
--
-- 不 backfill：历史行这三列为 NULL，报告侧按「无目标 / 无原因」处理。
-- ---------------------------------------------------------------

ALTER TABLE repair_trace
    ADD COLUMN reason VARCHAR(500) NULL COMMENT '动作说明 / 未接受原因（引擎人类可读描述）' AFTER accepted,
    ADD COLUMN target_day_no TINYINT NULL COMMENT '目标项所在天（修正前坐标）' AFTER target_item_id,
    ADD COLUMN target_order_no TINYINT NULL COMMENT '目标项当天序号（修正前坐标）' AFTER target_day_no;

-- 报告按 run 读取轨迹、iteration 升序；补复合索引避免全表扫描
CREATE INDEX idx_repair_trace_run_iter ON repair_trace (run_id, iteration);