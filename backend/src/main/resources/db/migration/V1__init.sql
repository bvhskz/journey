-- =====================================================================
-- V1__init.sql —— 智能行程助手 初始表结构（14 张表）
-- 依据：《详细设计说明书》§7 数据字段字典；契约 docs/openapi.yaml
-- 目标：MySQL 5.7 / 9.4 双兼容（InnoDB + utf8mb4）
-- 注意：表结构只允许由 Flyway 管理，禁止手改库后不同步本文件
-- =====================================================================

-- ---------------------------------------------------------------
-- M10 账号与行程管理：user
-- user 是 MySQL 9.x 保留字，统一使用反引号
-- ---------------------------------------------------------------
CREATE TABLE `user` (
    id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    nickname    VARCHAR(64)  NOT NULL COMMENT '昵称',
    created_at  DATETIME(6)  NOT NULL COMMENT '创建时间',
    PRIMARY KEY (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用户';

-- ---------------------------------------------------------------
-- M1 行程创建与生成：trip
-- ---------------------------------------------------------------
CREATE TABLE trip (
    id              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    user_id         BIGINT       NULL COMMENT '所属用户',
    destination     VARCHAR(64)  NOT NULL COMMENT '目的地城市（MVP 单城市）',
    start_date      DATE         NOT NULL COMMENT '开始日期',
    days            TINYINT      NOT NULL COMMENT '天数 1-7',
    pace            VARCHAR(16)  NOT NULL COMMENT '节奏 EASY/STANDARD/COMPACT',
    budget_min      INT          NOT NULL COMMENT '人均每日预算下限（元）',
    budget_max      INT          NOT NULL COMMENT '人均每日预算上限（元）',
    tags            JSON         NULL COMMENT '偏好标签数组，最多 5 个',
    origin          JSON         NULL COMMENT '出发地 {name,lng,lat}',
    transport_mode  VARCHAR(16)  NOT NULL DEFAULT 'TRANSIT' COMMENT '交通方式 WALKING/DRIVING/TRANSIT',
    status          VARCHAR(16)  NOT NULL DEFAULT 'DRAFT' COMMENT '状态 DRAFT/READY/VALIDATED',
    created_at      DATETIME(6)  NOT NULL COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_trip_user_id (user_id),
    KEY idx_trip_created_at (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '行程';

-- ---------------------------------------------------------------
-- trip_day：行程每天
-- ---------------------------------------------------------------
CREATE TABLE trip_day (
    id              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    trip_id         BIGINT       NOT NULL COMMENT '所属行程',
    date            DATE         NOT NULL COMMENT '当天日期',
    day_start_time  TIME         NOT NULL DEFAULT '09:00:00' COMMENT '当天起始时刻',
    order_no        TINYINT      NOT NULL COMMENT '天序号，从 1 开始',
    PRIMARY KEY (id),
    UNIQUE KEY uk_trip_day_trip_order (trip_id, order_no),
    KEY idx_trip_day_trip_id (trip_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '行程分天';

-- ---------------------------------------------------------------
-- trip_item：行程项（含调度计算结果与快照字段）
-- ---------------------------------------------------------------
CREATE TABLE trip_item (
    id                    BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    day_id                BIGINT        NOT NULL COMMENT '所属天',
    order_no              TINYINT       NOT NULL COMMENT '当天序号，从 1 开始',
    amap_poi_id           VARCHAR(64)   NULL COMMENT '高德 POI ID',
    poi_name_snapshot     VARCHAR(128)  NOT NULL COMMENT 'POI 名称快照',
    lng_snapshot          DECIMAL(10,6) NULL COMMENT '经度快照',
    lat_snapshot          DECIMAL(10,6) NULL COMMENT '纬度快照',
    category_rule_id      BIGINT        NULL COMMENT '命中的类别规则；未命中为空',
    duration_min          INT           NOT NULL COMMENT '游览时长（分钟）',
    duration_source       VARCHAR(32)   NOT NULL COMMENT '时长来源 poi_category_rule@v1 / fallback_rule',
    environment           VARCHAR(16)   NOT NULL COMMENT '环境 INDOOR/OUTDOOR/UNKNOWN',
    environment_source    VARCHAR(32)   NULL COMMENT '环境来源',
    requested_start_time  TIME          NULL COMMENT '用户请求开始时刻',
    earliest_start_time   TIME          NULL COMMENT '调度最早可开始时刻',
    computed_start_time   TIME          NULL COMMENT '调度计算开始时刻',
    computed_end_time     TIME          NULL COMMENT '调度计算结束时刻',
    commute_min           INT           NULL COMMENT '实际通勤时长（分钟）',
    buffer_min            INT           NOT NULL DEFAULT 10 COMMENT '项目间缓冲（分钟）',
    declared_commute_min  INT           NULL COMMENT '用户声明的通勤时长（分钟）',
    transport_mode        VARCHAR(16)   NULL COMMENT '该项交通方式',
    open_period_snapshot  JSON          NULL COMMENT '开放时段快照',
    poi_source            VARCHAR(32)   NULL COMMENT 'POI 数据来源',
    poi_fetched_at        DATETIME(6)   NULL COMMENT 'POI 数据获取时间',
    fixed_booking         TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '固定预约项 1=是',
    must_visit            TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '必去项 1=是',
    ruleset_version       VARCHAR(16)   NOT NULL COMMENT '规则集版本',
    PRIMARY KEY (id),
    UNIQUE KEY uk_trip_item_day_order (day_id, order_no),
    KEY idx_trip_item_day_id (day_id),
    KEY idx_trip_item_category_rule (category_rule_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '行程项';

-- ---------------------------------------------------------------
-- M11 异步任务与轮询：validation_job
-- ---------------------------------------------------------------
CREATE TABLE validation_job (
    id               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    trip_id          BIGINT       NOT NULL COMMENT '所属行程',
    type             VARCHAR(16)  NOT NULL COMMENT '任务类型 VALIDATE/REPAIR',
    stage            VARCHAR(16)  NOT NULL COMMENT '阶段 DATA/LOCAL/NETWORK/DONE',
    status           VARCHAR(16)  NOT NULL COMMENT '状态 QUEUED/RUNNING/PARTIAL/DONE/FAILED/CANCELLED',
    progress         TINYINT      NOT NULL DEFAULT 0 COMMENT '进度百分比',
    input_hash       VARCHAR(64)  NULL COMMENT '入参哈希（幂等）',
    error_code       VARCHAR(32)  NULL COMMENT '错误码',
    ruleset_version  VARCHAR(16)  NOT NULL COMMENT '规则集版本',
    created_at       DATETIME(6)  NOT NULL COMMENT '创建时间',
    finished_at      DATETIME(6)  NULL COMMENT '完成时间',
    PRIMARY KEY (id),
    KEY idx_job_trip_created (trip_id, created_at),
    KEY idx_job_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '校验任务';

-- ---------------------------------------------------------------
-- validation_run：一次校验运行结果（含快照）
-- ---------------------------------------------------------------
CREATE TABLE validation_run (
    id                   BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    trip_id              BIGINT      NOT NULL COMMENT '所属行程',
    job_id               BIGINT      NOT NULL COMMENT '所属任务',
    ruleset_version      VARCHAR(16) NOT NULL COMMENT '规则集版本',
    config_hash          VARCHAR(64) NOT NULL COMMENT '配置哈希',
    input_snapshot       JSON        NOT NULL COMMENT '输入快照（完整 TripInput）',
    report_snapshot      JSON        NULL COMMENT '报告快照',
    datasource_versions  JSON        NULL COMMENT '数据源版本',
    score                SMALLINT    NULL COMMENT '可行性评分 0-100',
    iterations           TINYINT     NOT NULL DEFAULT 0 COMMENT '修正迭代次数',
    status               VARCHAR(20) NULL COMMENT '状态 CONVERGED/NOT_CONVERGED',
    created_at           DATETIME(6) NOT NULL COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_run_trip_id (trip_id),
    KEY idx_run_job_id (job_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '校验运行';

-- ---------------------------------------------------------------
-- validation_finding：单条校验发现
-- ---------------------------------------------------------------
CREATE TABLE validation_finding (
    id               BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    run_id           BIGINT        NOT NULL COMMENT '所属运行',
    item_id          BIGINT        NULL COMMENT '关联行程项',
    item_day_no      TINYINT       NULL COMMENT 'itemRef 天序号',
    item_order_no    TINYINT       NULL COMMENT 'itemRef 当天序号',
    rule_code        VARCHAR(16)   NOT NULL COMMENT '规则码 R1.1-R4.2/W1',
    rule_version     VARCHAR(16)   NOT NULL COMMENT '规则版本',
    level            VARCHAR(16)   NOT NULL COMMENT '判定级别 PASS/WARN/FAIL/UNKNOWN/NA',
    evidence         JSON          NOT NULL COMMENT '证据 facts',
    suggestion       VARCHAR(500)  NULL COMMENT '修正建议',
    penalty          SMALLINT      NOT NULL DEFAULT 0 COMMENT '原始扣分',
    capped           TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '是否受封顶影响',
    duration_source  VARCHAR(32)   NULL COMMENT '时长来源',
    PRIMARY KEY (id),
    KEY idx_finding_run_id (run_id),
    KEY idx_finding_rule_code (rule_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '校验发现';

-- ---------------------------------------------------------------
-- M5 自动修正：repair_trace
-- ---------------------------------------------------------------
CREATE TABLE repair_trace (
    id                      BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    run_id                  BIGINT        NOT NULL COMMENT '所属运行',
    iteration               TINYINT       NOT NULL COMMENT '迭代轮次',
    action_code             VARCHAR(32)   NOT NULL COMMENT '动作码 REPLACE_POI 等',
    target_item_id          BIGINT        NULL COMMENT '目标行程项',
    state_hash              VARCHAR(64)   NOT NULL COMMENT '状态哈希',
    fail_count_before       INT           NOT NULL COMMENT '修正前 fail 数',
    fail_count_after        INT           NOT NULL COMMENT '修正后 fail 数',
    weighted_penalty_before DECIMAL(8,2)  NOT NULL COMMENT '修正前未封顶惩罚和',
    weighted_penalty_after  DECIMAL(8,2)  NOT NULL COMMENT '修正后未封顶惩罚和',
    score_before            SMALLINT      NULL COMMENT '修正前评分',
    score_after             SMALLINT      NULL COMMENT '修正后评分',
    accepted                TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '是否被接受',
    created_at              DATETIME(6)   NOT NULL COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_repair_trace_run_id (run_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '修正轨迹';

-- ---------------------------------------------------------------
-- M11 日志与统计：rule_stats
-- ---------------------------------------------------------------
CREATE TABLE rule_stats (
    id                    BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    rule_code             VARCHAR(16) NOT NULL COMMENT '规则码',
    stat_date             DATE        NOT NULL COMMENT '统计日期',
    run_count             INT         NOT NULL DEFAULT 0 COMMENT '运行次数',
    hit_count             INT         NOT NULL DEFAULT 0 COMMENT '命中次数',
    fail_count            INT         NOT NULL DEFAULT 0 COMMENT 'fail 次数',
    warn_count            INT         NOT NULL DEFAULT 0 COMMENT 'warn 次数',
    false_positive_count  INT         NOT NULL DEFAULT 0 COMMENT '误报次数',
    avg_latency_ms        INT         NULL COMMENT '平均耗时（毫秒）',
    PRIMARY KEY (id),
    UNIQUE KEY uk_rule_stats_code_date (rule_code, stat_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '规则统计';

-- ---------------------------------------------------------------
-- M2 POI 真实性校验：poi_knowledge（人工知识库）
-- ---------------------------------------------------------------
CREATE TABLE poi_knowledge (
    id                    BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    amap_poi_id           VARCHAR(64)   NULL COMMENT '高德 POI ID',
    name                  VARCHAR(128)  NOT NULL COMMENT 'POI 名称',
    city                  VARCHAR(64)   NULL COMMENT '所在城市',
    closed_dates          JSON          NULL COMMENT '闭馆日 [{date,reason,source,checked_at}]',
    duration_override_min INT           NULL COMMENT '人工时长覆盖（优先于类别规则）',
    environment_override  VARCHAR(16)   NULL COMMENT '人工环境覆盖',
    price_min             DECIMAL(10,2) NULL COMMENT '门票最低价',
    price_max             DECIMAL(10,2) NULL COMMENT '门票最高价',
    source                VARCHAR(255)  NOT NULL COMMENT '数据来源',
    confidence            DECIMAL(3,2)  NULL COMMENT '置信度 0-1',
    updated_at            DATETIME(6)   NOT NULL COMMENT '更新时间',
    ruleset_version       VARCHAR(16)   NOT NULL COMMENT '规则集版本',
    PRIMARY KEY (id),
    KEY idx_poi_knowledge_amap_id (amap_poi_id),
    KEY idx_poi_knowledge_name (name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'POI 人工知识库';

-- ---------------------------------------------------------------
-- poi_open_period：POI 每周开放时段
-- ---------------------------------------------------------------
CREATE TABLE poi_open_period (
    id                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    poi_knowledge_id  BIGINT       NOT NULL COMMENT '所属知识库条目',
    weekday           TINYINT      NOT NULL COMMENT '星期 1-7（1=周一）',
    open_time         TIME         NOT NULL COMMENT '开放时刻',
    close_time        TIME         NOT NULL COMMENT '关闭时刻',
    last_entry_time   TIME         NULL COMMENT '最后入场时刻',
    valid_from        DATE         NULL COMMENT '生效起',
    valid_to          DATE         NULL COMMENT '生效止',
    source            VARCHAR(255) NOT NULL COMMENT '数据来源',
    updated_at        DATETIME(6)  NOT NULL COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_open_period_poi_weekday (poi_knowledge_id, weekday),
    KEY idx_open_period_poi_id (poi_knowledge_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'POI 开放时段';

-- ---------------------------------------------------------------
-- M3 类别规则：poi_category_rule（V2 落 7 条种子）
-- ---------------------------------------------------------------
CREATE TABLE poi_category_rule (
    id                     BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    rule_key               VARCHAR(64)  NOT NULL COMMENT '规则键，唯一',
    amap_type_pattern      VARCHAR(512) NOT NULL COMMENT '高德 typecode/type 匹配串，| 分隔；空串=兜底',
    duration_min           INT          NOT NULL COMMENT '默认游览时长（分钟）',
    environment            VARCHAR(16)  NOT NULL COMMENT '环境 INDOOR/OUTDOOR/UNKNOWN',
    priority               INT          NOT NULL COMMENT '优先级，越大越优先',
    fallback_duration_min  INT          NOT NULL COMMENT '兜底时长（分钟）',
    source                 VARCHAR(32)  NOT NULL COMMENT '来源 LLM/AMAP/MANUAL/CONFIG',
    updated_at             DATETIME(6)  NOT NULL COMMENT '更新时间',
    ruleset_version        VARCHAR(16)  NOT NULL COMMENT '规则集版本',
    PRIMARY KEY (id),
    UNIQUE KEY uk_category_rule_key (rule_key),
    KEY idx_category_rule_priority (priority)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'POI 类别规则';

-- ---------------------------------------------------------------
-- M2 缓存：poi_search_cache（搜索层）
-- ---------------------------------------------------------------
CREATE TABLE poi_search_cache (
    cache_key   VARCHAR(128)  NOT NULL COMMENT '缓存键（主键）',
    city        VARCHAR(64)   NOT NULL COMMENT '城市',
    keyword     VARCHAR(128)  NOT NULL COMMENT '关键词',
    types       VARCHAR(255)  NULL COMMENT '类型过滤',
    radius_m    INT           NULL COMMENT '搜索半径（米）',
    center_lng  DECIMAL(10,6) NULL COMMENT '中心经度',
    center_lat  DECIMAL(10,6) NULL COMMENT '中心纬度',
    raw_json    JSON          NULL COMMENT '高德原始返回',
    source      VARCHAR(32)   NOT NULL DEFAULT 'amap' COMMENT '数据来源',
    fetched_at  DATETIME(6)   NOT NULL COMMENT '获取时间',
    expires_at  DATETIME(6)   NOT NULL COMMENT '过期时间',
    PRIMARY KEY (cache_key),
    KEY idx_search_cache_expires (expires_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'POI 搜索缓存';

-- ---------------------------------------------------------------
-- M2 缓存：poi_cache（POI 明细层）
-- ---------------------------------------------------------------
CREATE TABLE poi_cache (
    amap_poi_id  VARCHAR(64)   NOT NULL COMMENT '高德 POI ID（主键）',
    name         VARCHAR(128)  NOT NULL COMMENT '名称',
    city         VARCHAR(64)   NOT NULL COMMENT '城市',
    lng          DECIMAL(10,6) NOT NULL COMMENT '经度',
    lat          DECIMAL(10,6) NOT NULL COMMENT '纬度',
    typecode     VARCHAR(32)   NULL COMMENT '高德 typecode',
    type         VARCHAR(255)  NULL COMMENT '高德 type 路径',
    source       VARCHAR(32)   NOT NULL COMMENT '数据来源',
    fetched_at   DATETIME(6)   NOT NULL COMMENT '获取时间',
    expires_at   DATETIME(6)   NOT NULL COMMENT '过期时间',
    PRIMARY KEY (amap_poi_id),
    KEY idx_poi_cache_expires (expires_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'POI 明细缓存';