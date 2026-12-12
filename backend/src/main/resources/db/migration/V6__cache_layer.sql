-- ---------------------------------------------------------------
-- V6：3.7 缓存层支持（L2 共享缓存）
--
-- 内容：
--  1) poi_cache 补 payload_json：B 的 PoiCandidate 可能带 province/adcode/address 等
--     适配器专属字段，为避免每加字段就改表，统一存储原始 payload。
--     既有列（name/city/lng/lat/typecode/type）保留，供索引与排障查询。
--  2) poi_cache 补 missing：负缓存哨兵（detail 返回 null 时写入，TTL 30min）。
--  3) poi_search_cache 补 missing：负缓存哨兵（空列表时写入）。
--  4) 新增 route_cache：路径规划缓存（按 mode 区分 TTL，见 data/cache_policy.json）。
--
-- 口径来源：data/cache_policy.json 与《缓存前缀与键统一口径》。
-- 负缓存（MISSING）表示「查询成功但确实没有结果」，与「外部失败」严格区分：
-- 外部失败（超时/配额/限流）绝不写缓存，避免把临时故障固化。
-- ---------------------------------------------------------------

ALTER TABLE poi_cache
    ADD COLUMN payload_json JSON NULL COMMENT '适配器原始返回（含 province/adcode/address 等扩展字段）' AFTER `type`,
    ADD COLUMN missing TINYINT(1) NOT NULL DEFAULT 0 COMMENT '负缓存哨兵：1 表示该 POI 确认不存在' AFTER payload_json;

ALTER TABLE poi_search_cache
    ADD COLUMN missing TINYINT(1) NOT NULL DEFAULT 0 COMMENT '负缓存哨兵：1 表示该查询确认无结果' AFTER raw_json;

-- ---------------------------------------------------------------
-- 路径规划缓存
-- ---------------------------------------------------------------
CREATE TABLE route_cache (
    cache_key     VARCHAR(255)  NOT NULL COMMENT '缓存键 route|MODE|origin|destination[|city]',
    mode          VARCHAR(16)   NOT NULL COMMENT 'WALKING / DRIVING / TRANSIT',
    origin        VARCHAR(32)   NOT NULL COMMENT '起点 lng,lat（6 位小数）',
    destination   VARCHAR(32)   NOT NULL COMMENT '终点 lng,lat（6 位小数）',
    city          VARCHAR(64)   NULL COMMENT 'TRANSIT 必填，其它为空',
    duration_min  INT           NULL COMMENT '预计耗时（分钟）；负缓存时为 NULL',
    distance_m    INT           NULL COMMENT '距离（米）；负缓存时为 NULL',
    missing       TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '负缓存哨兵：1 表示该起终点确认无可用路线',
    payload_json  JSON          NULL COMMENT '适配器原始返回',
    source        VARCHAR(32)   NOT NULL DEFAULT 'amap' COMMENT '数据来源',
    fetched_at    DATETIME(6)   NOT NULL COMMENT '获取时间',
    expires_at    DATETIME(6)   NOT NULL COMMENT '过期时间',
    PRIMARY KEY (cache_key),
    KEY idx_route_cache_expires (expires_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '路径规划缓存';