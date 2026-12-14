-- ---------------------------------------------------------------
-- V7：补种阶段三 B-3.2 的 10 条新 POI 与 67 行开放时段
--
-- 来源：data/poi_knowledge_25条.csv（V5 已落 15 条之后的 10 条）
--       data/poi_open_period_v3.csv（这 10 个 POI 的周时段 67 行，周闭馆不写行）
-- 说明：只做增量插入，不修改 V5 已有的 15 条 POI 与开放时段；
--       价格未核实沿用 CSV 空值 → NULL；closed_dates 为 JSON；
--       poi_open_period 通过 amap_poi_id 子查询关联 poi_knowledge.id。
-- ---------------------------------------------------------------

INSERT INTO poi_knowledge
    (amap_poi_id, name, city, category_rule_key, closed_dates,
     duration_override_min, environment_override, price_min, price_max,
     source, confidence, updated_at, ruleset_version)
VALUES
    ('B00140BDXJ', '广东美术馆', '广州', 'museum_art', '[]', 120, 'INDOOR', NULL, NULL, '高德POI实测 typecode=140400 type=科教文化服务;美术馆;美术馆 address=二沙岛烟雨路38号 ; 采集于 2026-12-11 ; 价格未核实留空（DB null）', 'HIGH', '2026-12-11 00:00:00', '1.0.0'),
    ('B00140UOK2', '余荫山房', '广州', 'garden_park', '[]', 90, 'OUTDOOR', 18, 18, '高德POI实测 typecode=110202 type=风景名胜;风景名胜;国家级景点 address=南村北大街 ; 采集于 2026-12-11 ; 价格：余荫山房官网游览须知 全票18元 核于2026-12-11', 'HIGH', '2026-12-11 00:00:00', '1.0.0'),
    ('B00140U00B', '六榕寺', '广州', 'temple_tower', '[]', 45, 'OUTDOOR', 0, 0, '高德POI实测 typecode=110205 type=风景名胜;风景名胜;寺庙道观 address=六榕路87号 ; 采集于 2026-12-11 ; 价格：广州市越秀区政府参观指引 门票免费 核于2026-12-11', 'HIGH', '2026-12-11 00:00:00', '1.0.0'),
    ('B0LKDCNQKT', '上下九步行街', '广州', 'historic_street', '[]', 90, 'OUTDOOR', 0, 0, '高德POI实测 typecode=190301 type=地名地址信息;交通地名;道路名 address=荔湾区 ; 采集于 2026-12-11 ; 价格：上下九步行街景点资料 门票免费全天开放 核于2026-12-11', 'HIGH', '2026-12-11 00:00:00', '1.0.0'),
    ('B00141SCP5', '荔枝湾', '广州', 'historic_street', '[]', 90, 'OUTDOOR', 0, 0, '高德POI实测 typecode=080603 type=体育休闲服务;影剧院;剧场 address=龙津西路155号荔湾湖公园(东南角) ; 采集于 2026-12-11 ; 价格：荔枝湾涌景点资料 免费入场 核于2026-12-11', 'HIGH', '2026-12-11 00:00:00', '1.0.0'),
    ('B001408FD2', '黄埔军校旧址', '广州', 'museum_art', '[]', 120, 'INDOOR', NULL, NULL, '高德POI实测 typecode=110204 type=风景名胜;风景名胜;纪念馆 address=军校路170号大院 ; 采集于 2026-12-11 ; 价格未核实留空（DB null）', 'HIGH', '2026-12-11 00:00:00', '1.0.0'),
    ('B00140UFB8', '流花湖公园', '广州', 'garden_park', '[]', 90, 'OUTDOOR', 0, 0, '高德POI实测 typecode=110101 type=风景名胜;公园广场;公园 address=东风西路163号 ; 采集于 2026-12-11 ; 价格：广州文旅/南方+ 公园免费 核于2026-12-11', 'HIGH', '2026-12-11 00:00:00', '1.0.0'),
    ('B00140W60B', '海心沙', '广州', 'garden_park', '[]', 90, 'OUTDOOR', 0, 0, '高德POI实测 typecode=110101 type=风景名胜;公园广场;公园 address=临江大道(海心沙地铁站A口步行380米) ; 采集于 2026-12-11 ; 价格：海心沙亚运公园景点资料 免费入场 核于2026-12-11', 'HIGH', '2026-12-11 00:00:00', '1.0.0'),
    ('B0FFKIQ1AR', '广州艺术博物院', '广州', 'museum_art', '[]', 120, 'INDOOR', NULL, NULL, '高德POI实测 typecode=140100 type=科教文化服务;博物馆;博物馆 address=艺苑路198号(赤岗塔地铁站B口步行140米) ; 采集于 2026-12-11 ; 价格未核实留空（DB null）', 'HIGH', '2026-12-11 00:00:00', '1.0.0'),
    ('B0IBSSLU04', '新河浦历史街区', '广州', 'historic_street', '[]', 90, 'OUTDOOR', 0, 0, '高德POI实测 typecode=110200 type=风景名胜;风景名胜;风景名胜 address=新河浦路 ; 采集于 2026-12-11 ; 价格：新河浦历史街区景点资料 免费入场 核于2026-12-11', 'HIGH', '2026-12-11 00:00:00', '1.0.0');

INSERT INTO poi_open_period
    (poi_knowledge_id, weekday, open_time, close_time,
     last_entry_time, valid_from, valid_to, source, updated_at)
VALUES
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140BDXJ' LIMIT 1), 2, '09:00', '17:00', '16:30', NULL, NULL, '广东美术馆官网参观指南：周二至周日9:00-17:00(16:30停止入场)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140BDXJ' LIMIT 1), 3, '09:00', '17:00', '16:30', NULL, NULL, '广东美术馆官网参观指南：周二至周日9:00-17:00(16:30停止入场)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140BDXJ' LIMIT 1), 4, '09:00', '17:00', '16:30', NULL, NULL, '广东美术馆官网参观指南：周二至周日9:00-17:00(16:30停止入场)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140BDXJ' LIMIT 1), 5, '09:00', '17:00', '16:30', NULL, NULL, '广东美术馆官网参观指南：周二至周日9:00-17:00(16:30停止入场)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140BDXJ' LIMIT 1), 6, '09:00', '17:00', '16:30', NULL, NULL, '广东美术馆官网参观指南：周二至周日9:00-17:00(16:30停止入场)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140BDXJ' LIMIT 1), 7, '09:00', '17:00', '16:30', NULL, NULL, '广东美术馆官网参观指南：周二至周日9:00-17:00(16:30停止入场)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140UOK2' LIMIT 1), 1, '08:00', '18:00', '17:00', NULL, NULL, '余荫山房官网游览须知：8:00-18:00全年，17:00停止售票入园', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140UOK2' LIMIT 1), 2, '08:00', '18:00', '17:00', NULL, NULL, '余荫山房官网游览须知：8:00-18:00全年，17:00停止售票入园', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140UOK2' LIMIT 1), 3, '08:00', '18:00', '17:00', NULL, NULL, '余荫山房官网游览须知：8:00-18:00全年，17:00停止售票入园', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140UOK2' LIMIT 1), 4, '08:00', '18:00', '17:00', NULL, NULL, '余荫山房官网游览须知：8:00-18:00全年，17:00停止售票入园', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140UOK2' LIMIT 1), 5, '08:00', '18:00', '17:00', NULL, NULL, '余荫山房官网游览须知：8:00-18:00全年，17:00停止售票入园', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140UOK2' LIMIT 1), 6, '08:00', '18:00', '17:00', NULL, NULL, '余荫山房官网游览须知：8:00-18:00全年，17:00停止售票入园', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140UOK2' LIMIT 1), 7, '08:00', '18:00', '17:00', NULL, NULL, '余荫山房官网游览须知：8:00-18:00全年，17:00停止售票入园', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140U00B' LIMIT 1), 1, '08:00', '16:30', '16:00', NULL, NULL, '广州市越秀区政府参观指引：8:00-16:30；2026越秀发布：16:00停止入园', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140U00B' LIMIT 1), 2, '08:00', '16:30', '16:00', NULL, NULL, '广州市越秀区政府参观指引：8:00-16:30；2026越秀发布：16:00停止入园', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140U00B' LIMIT 1), 3, '08:00', '16:30', '16:00', NULL, NULL, '广州市越秀区政府参观指引：8:00-16:30；2026越秀发布：16:00停止入园', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140U00B' LIMIT 1), 4, '08:00', '16:30', '16:00', NULL, NULL, '广州市越秀区政府参观指引：8:00-16:30；2026越秀发布：16:00停止入园', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140U00B' LIMIT 1), 5, '08:00', '16:30', '16:00', NULL, NULL, '广州市越秀区政府参观指引：8:00-16:30；2026越秀发布：16:00停止入园', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140U00B' LIMIT 1), 6, '08:00', '16:30', '16:00', NULL, NULL, '广州市越秀区政府参观指引：8:00-16:30；2026越秀发布：16:00停止入园', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140U00B' LIMIT 1), 7, '08:00', '16:30', '16:00', NULL, NULL, '广州市越秀区政府参观指引：8:00-16:30；2026越秀发布：16:00停止入园', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0LKDCNQKT' LIMIT 1), 1, '00:00', '23:59', NULL, NULL, NULL, '上下九步行街景点资料：全天开放、免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0LKDCNQKT' LIMIT 1), 2, '00:00', '23:59', NULL, NULL, NULL, '上下九步行街景点资料：全天开放、免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0LKDCNQKT' LIMIT 1), 3, '00:00', '23:59', NULL, NULL, NULL, '上下九步行街景点资料：全天开放、免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0LKDCNQKT' LIMIT 1), 4, '00:00', '23:59', NULL, NULL, NULL, '上下九步行街景点资料：全天开放、免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0LKDCNQKT' LIMIT 1), 5, '00:00', '23:59', NULL, NULL, NULL, '上下九步行街景点资料：全天开放、免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0LKDCNQKT' LIMIT 1), 6, '00:00', '23:59', NULL, NULL, NULL, '上下九步行街景点资料：全天开放、免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0LKDCNQKT' LIMIT 1), 7, '00:00', '23:59', NULL, NULL, NULL, '上下九步行街景点资料：全天开放、免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00141SCP5' LIMIT 1), 1, '00:00', '23:59', NULL, NULL, NULL, '荔枝湾涌景点资料：全年全天开放；大戏台演出另计', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00141SCP5' LIMIT 1), 2, '00:00', '23:59', NULL, NULL, NULL, '荔枝湾涌景点资料：全年全天开放；大戏台演出另计', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00141SCP5' LIMIT 1), 3, '00:00', '23:59', NULL, NULL, NULL, '荔枝湾涌景点资料：全年全天开放；大戏台演出另计', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00141SCP5' LIMIT 1), 4, '00:00', '23:59', NULL, NULL, NULL, '荔枝湾涌景点资料：全年全天开放；大戏台演出另计', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00141SCP5' LIMIT 1), 5, '00:00', '23:59', NULL, NULL, NULL, '荔枝湾涌景点资料：全年全天开放；大戏台演出另计', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00141SCP5' LIMIT 1), 6, '00:00', '23:59', NULL, NULL, NULL, '荔枝湾涌景点资料：全年全天开放；大戏台演出另计', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00141SCP5' LIMIT 1), 7, '00:00', '23:59', NULL, NULL, NULL, '荔枝湾涌景点资料：全年全天开放；大戏台演出另计', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B001408FD2' LIMIT 1), 2, '09:00', '17:00', '16:30', NULL, NULL, '黄埔军校旧址纪念馆官网：周二至周日9:00-17:00(16:30停止入馆)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B001408FD2' LIMIT 1), 3, '09:00', '17:00', '16:30', NULL, NULL, '黄埔军校旧址纪念馆官网：周二至周日9:00-17:00(16:30停止入馆)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B001408FD2' LIMIT 1), 4, '09:00', '17:00', '16:30', NULL, NULL, '黄埔军校旧址纪念馆官网：周二至周日9:00-17:00(16:30停止入馆)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B001408FD2' LIMIT 1), 5, '09:00', '17:00', '16:30', NULL, NULL, '黄埔军校旧址纪念馆官网：周二至周日9:00-17:00(16:30停止入馆)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B001408FD2' LIMIT 1), 6, '09:00', '17:00', '16:30', NULL, NULL, '黄埔军校旧址纪念馆官网：周二至周日9:00-17:00(16:30停止入馆)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B001408FD2' LIMIT 1), 7, '09:00', '17:00', '16:30', NULL, NULL, '黄埔军校旧址纪念馆官网：周二至周日9:00-17:00(16:30停止入馆)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140UFB8' LIMIT 1), 1, '06:00', '22:00', NULL, NULL, NULL, '广州文旅/南方+：流花湖公园每日6:00-22:00，免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140UFB8' LIMIT 1), 2, '06:00', '22:00', NULL, NULL, NULL, '广州文旅/南方+：流花湖公园每日6:00-22:00，免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140UFB8' LIMIT 1), 3, '06:00', '22:00', NULL, NULL, NULL, '广州文旅/南方+：流花湖公园每日6:00-22:00，免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140UFB8' LIMIT 1), 4, '06:00', '22:00', NULL, NULL, NULL, '广州文旅/南方+：流花湖公园每日6:00-22:00，免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140UFB8' LIMIT 1), 5, '06:00', '22:00', NULL, NULL, NULL, '广州文旅/南方+：流花湖公园每日6:00-22:00，免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140UFB8' LIMIT 1), 6, '06:00', '22:00', NULL, NULL, NULL, '广州文旅/南方+：流花湖公园每日6:00-22:00，免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140UFB8' LIMIT 1), 7, '06:00', '22:00', NULL, NULL, NULL, '广州文旅/南方+：流花湖公园每日6:00-22:00，免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140W60B' LIMIT 1), 1, '07:00', '23:00', NULL, NULL, NULL, '海心沙亚运公园景点资料：07:00-23:00，免费入场', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140W60B' LIMIT 1), 2, '07:00', '23:00', NULL, NULL, NULL, '海心沙亚运公园景点资料：07:00-23:00，免费入场', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140W60B' LIMIT 1), 3, '07:00', '23:00', NULL, NULL, NULL, '海心沙亚运公园景点资料：07:00-23:00，免费入场', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140W60B' LIMIT 1), 4, '07:00', '23:00', NULL, NULL, NULL, '海心沙亚运公园景点资料：07:00-23:00，免费入场', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140W60B' LIMIT 1), 5, '07:00', '23:00', NULL, NULL, NULL, '海心沙亚运公园景点资料：07:00-23:00，免费入场', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140W60B' LIMIT 1), 6, '07:00', '23:00', NULL, NULL, NULL, '海心沙亚运公园景点资料：07:00-23:00，免费入场', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B00140W60B' LIMIT 1), 7, '07:00', '23:00', NULL, NULL, NULL, '海心沙亚运公园景点资料：07:00-23:00，免费入场', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0FFKIQ1AR' LIMIT 1), 2, '09:00', '17:30', '17:00', NULL, NULL, '广州艺术博物院官网：周二至周日9:00-17:30(17:00停止入场)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0FFKIQ1AR' LIMIT 1), 3, '09:00', '17:30', '17:00', NULL, NULL, '广州艺术博物院官网：周二至周日9:00-17:30(17:00停止入场)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0FFKIQ1AR' LIMIT 1), 4, '09:00', '17:30', '17:00', NULL, NULL, '广州艺术博物院官网：周二至周日9:00-17:30(17:00停止入场)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0FFKIQ1AR' LIMIT 1), 5, '09:00', '17:30', '17:00', NULL, NULL, '广州艺术博物院官网：周二至周日9:00-17:30(17:00停止入场)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0FFKIQ1AR' LIMIT 1), 6, '09:00', '17:30', '17:00', NULL, NULL, '广州艺术博物院官网：周二至周日9:00-17:30(17:00停止入场)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0FFKIQ1AR' LIMIT 1), 7, '09:00', '17:30', '17:00', NULL, NULL, '广州艺术博物院官网：周二至周日9:00-17:30(17:00停止入场)，周一闭馆', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0IBSSLU04' LIMIT 1), 1, '00:00', '23:59', NULL, NULL, NULL, '新河浦历史文化街区景点资料：24小时全年无休、免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0IBSSLU04' LIMIT 1), 2, '00:00', '23:59', NULL, NULL, NULL, '新河浦历史文化街区景点资料：24小时全年无休、免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0IBSSLU04' LIMIT 1), 3, '00:00', '23:59', NULL, NULL, NULL, '新河浦历史文化街区景点资料：24小时全年无休、免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0IBSSLU04' LIMIT 1), 4, '00:00', '23:59', NULL, NULL, NULL, '新河浦历史文化街区景点资料：24小时全年无休、免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0IBSSLU04' LIMIT 1), 5, '00:00', '23:59', NULL, NULL, NULL, '新河浦历史文化街区景点资料：24小时全年无休、免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0IBSSLU04' LIMIT 1), 6, '00:00', '23:59', NULL, NULL, NULL, '新河浦历史文化街区景点资料：24小时全年无休、免费', '2026-12-11 00:00:00'),
    ((SELECT id FROM poi_knowledge WHERE amap_poi_id = 'B0IBSSLU04' LIMIT 1), 7, '00:00', '23:59', NULL, NULL, NULL, '新河浦历史文化街区景点资料：24小时全年无休、免费', '2026-12-11 00:00:00');
