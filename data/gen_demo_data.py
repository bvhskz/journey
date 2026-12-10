#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""B-2.6 演示数据包生成脚本（可复算）。

按组长 PR#15 review（P0×4 + P1×3 + P2×3）修订：
  P0-1 C04 改用任务书原样本：广东省博物馆 12-13 周日 16:30（R2.3 + R2.4 双 FAIL）
  P0-2 补 N/A 场景 C13（Day1 1 项、Day2 空日、tags=[]，覆盖 R2.4/R3.1/R3.2/R4.1 N/A）
  P0-3 生成 data/tag_mapping.json（poiTags 优先 categoryTags）
  P0-4 通勤 fixture 键改 amapPoiId（缺失退名称），删除 default_commute_min
  P1-5 expected 补全引擎实跑确认的附加 finding
  P1-6 基线快照补 _meta.expected
  P1-7 expected 统一契约枚举（PASS/WARN/FAIL/UNKNOWN/NA）+ reason 码 + itemRef
  P2-8 文件改名 commute_fixture.json / violation_samples.json
  P2-9 补任务书 V3/V4 必需腿
  P2-10 交付说明补价格映射；脚本输出 LF

输出：
  data/commute_fixture.json    手写通勤 fixture（amapPoiId 键，D 2.7 直接查表）
  data/violation_samples.json  演示场景包
  data/tag_mapping.json        POI 偏好标签映射
"""
from __future__ import annotations

import csv
import json
import math
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DATA = ROOT / "data"

ORIGIN = {"name": "广州南站", "lng": 113.269, "lat": 22.988}

# key: (amap_poi_id, name, lng, lat, categoryRuleKey, tags, coord_source)
POIS = {
    "chenjiaci": ("B00140B59N", "陈家祠", 113.245448, 23.12715, "museum_art", ["博物馆", "历史文化"], "amap_measured"),
    "yongqingfang": ("B0IUPDSJHU", "永庆坊", 113.237495, 23.114821, "historic_street", ["历史街区", "岭南文化"], "amap_measured"),
    "shamian": ("B0FFHOSSGH", "沙面", 113.244611, 23.108002, "historic_street", ["历史街区", "欧式建筑"], "amap_measured"),
    "canton_tower": ("B00140WBI1", "广州塔", 113.324521, 23.106428, "temple_tower", ["城市地标", "观景"], "amap_measured"),
    "guangdong_museum": ("B00140U6L3", "广东省博物馆", 113.326369, 23.114763, "museum_art", ["博物馆", "历史文化"], "amap_measured"),
    "nanyuewang": ("B00140USZS", "南越王博物院", 113.269853, 23.126878, "museum_art", ["博物馆", "历史文化"], "amap_measured"),
    "baiyunshan": ("B0014014AD", "白云山", 113.297041, 23.180245, "garden_park", ["自然公园", "登高"], "amap_measured"),
    "sacred_heart_cathedral": ("B00140UHIZ", "石室圣心大教堂", 113.251000, 23.118000, "temple_tower", ["历史建筑", "宗教"], "demo_estimated"),
    "zhao_shaoang_residence": ("B0M6VAIWB9", "赵少昂旧居陈列馆", 113.252000, 23.121000, "museum_art", ["博物馆", "艺术"], "demo_estimated"),
    "test_unknown": ("TEST_UNKNOWN", "测试未知POI", 113.270000, 23.130000, None, [], "demo_estimated"),
}
ID_TO_KEY = {v[0]: k for k, v in POIS.items()}

# 7 个演示 POI 价格映射（任务书 §3，P2-10）
PRICE_MAP = {
    "chenjiaci": (10, 10), "yongqingfang": (0, 0), "shamian": (0, 0),
    "canton_tower": (150, 150), "guangdong_museum": (0, 0),
    "nanyuewang": (10, 10), "baiyunshan": (5, 5),
}
# 类别默认标签（tag_mapping 的 categoryTags 回退）
CATEGORY_TAGS = {
    "museum_art": ["博物馆", "历史文化"],
    "historic_street": ["历史街区", "岭南文化"],
    "temple_tower": ["城市地标", "观景"],
    "garden_park": ["自然公园", "登高"],
}


def haversine_km(lng1: float, lat1: float, lng2: float, lat2: float) -> float:
    r = 6371.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp = math.radians(lat2 - lat1)
    dl = math.radians(lng2 - lng1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(math.sqrt(a))


def commute_minutes(a_key: str, b_key: str, mode: str = "TRANSIT") -> int:
    if a_key == "ORIGIN":
        a_lng, a_lat = ORIGIN["lng"], ORIGIN["lat"]
    else:
        _, _, a_lng, a_lat, *_ = POIS[a_key]
    _, _, b_lng, b_lat, *_ = POIS[b_key]
    d = haversine_km(a_lng, a_lat, b_lng, b_lat)
    if mode == "WALKING":
        return max(3, round(d / 4.5 * 60))
    return max(5, round(d / 25.0 * 60 + 5))


def item(key: str, order: int, day: int = 1, requested: str | None = None,
         mode: str = "TRANSIT", fixed: bool = False, must: bool = False) -> dict:
    pid, name, lng, lat, cat, tags, _ = POIS[key]
    out = {
        "dayNo": day, "orderNo": order, "amapPoiId": pid, "poiName": name,
        "lng": lng, "lat": lat, "transportMode": mode,
        "fixedBooking": fixed, "mustVisit": must,
    }
    if requested:
        out["requestedStartTime"] = requested
    return out


def trip(date: str, tags: list[str], bmin: int, bmax: int,
         origin: bool = True, pace: str = "STANDARD", days: int = 1) -> dict:
    return {
        "destinationCity": "广州", "startDate": date, "days": days, "pace": pace,
        "budgetMin": bmin, "budgetMax": bmax, "tags": tags,
        "origin": dict(ORIGIN) if origin else None, "transportMode": "TRANSIT",
    }


def payload(items: list[dict], day_start: str = "09:00", two_days: bool = False) -> dict:
    days = [{"dayNo": 1, "dayStartTime": day_start}]
    if two_days:
        days.append({"dayNo": 2, "dayStartTime": day_start})
    return {"days": days, "items": items, "lock": True}


def f(level: str, code: str, day: int | None, order: int, reason: str) -> dict:
    """契约枚举 + 原因码 + itemRef 的 finding 期望（P1-7）。"""
    out = {"ruleCode": code, "level": level.upper(), "reason": reason}
    if day is not None:
        out["itemRef"] = {"dayNo": day, "orderNo": order}
    return out


def case(case_id: str, name: str, purpose: str, rules: list[str], date: str,
         t: dict, p: dict, findings: list[dict], notes: str = "") -> dict:
    hints = {}
    for it in p["items"]:
        k = ID_TO_KEY.get(it["amapPoiId"])
        if k and k in POIS:
            hints[it["amapPoiId"]] = {
                "categoryRuleKey": POIS[k][4], "tags": POIS[k][5],
                "coordSource": POIS[k][6],
                "durationMin": None, "environment": None,
            }
            kd = knowledge_row(k)
            if kd:
                hints[it["amapPoiId"]]["durationMin"] = int(kd["duration_override_min"])
                hints[it["amapPoiId"]]["environment"] = kd["environment_override"]
    return {
        "caseId": case_id, "name": name, "purpose": purpose, "rules": rules,
        "date": date, "trip": t, "trip_input": p,
        "expected": {"findings": findings}, "engine_hints": hints, "notes": notes,
    }


_KNOWLEDGE_CACHE: dict[str, dict] | None = None


def knowledge_row(key: str) -> dict | None:
    global _KNOWLEDGE_CACHE
    if _KNOWLEDGE_CACHE is None:
        _KNOWLEDGE_CACHE = {}
        with open(DATA / "poi_knowledge_15条.csv", encoding="utf-8-sig", newline="") as fh:
            for row in csv.DictReader(fh):
                _KNOWLEDGE_CACHE[row["poi_key"]] = row
    return _KNOWLEDGE_CACHE.get(key)


def build_cases() -> list[dict]:
    all_rules = ["R2.3", "R2.4", "R3.1", "R3.2", "R4.1", "R4.2"]
    cases = []

    # C01 全 pass 基线
    cases.append(case(
        "C01_BASE_PASS", "两日游全 pass 基线", "T7 / 六条规则全绿",
        all_rules, "2026-12-12",
        {
            "destinationCity": "广州", "startDate": "2026-12-12", "days": 2,
            "pace": "STANDARD", "budgetMin": 0, "budgetMax": 800,
            "tags": ["博物馆", "历史街区", "城市地标"],
            "origin": dict(ORIGIN), "transportMode": "TRANSIT",
        },
        {
            "days": [{"dayNo": 1, "dayStartTime": "09:00"}, {"dayNo": 2, "dayStartTime": "09:00"}],
            "items": [
                item("chenjiaci", 1, 1, "10:30", must=True),
                item("yongqingfang", 2, 1),
                item("shamian", 3, 1, mode="WALKING"),
                item("canton_tower", 4, 1, "16:00", fixed=True, must=True),
                item("guangdong_museum", 1, 2, "09:30", must=True),
                item("nanyuewang", 2, 2),
                item("baiyunshan", 3, 2),
            ],
            "lock": True,
        },
        [f("PASS", r, None, 0, "") for r in all_rules],
        "B-2.2 快照终版；周末避开闭馆，Day1/Day2 均 < 9h。",
    ))

    # C02 周一闭馆
    cases.append(case(
        "C02_CLOSED_MONDAY", "周一闭馆馆", "T3 / R2.3 closedDay",
        ["R2.3"], "2026-12-14",
        trip("2026-12-14", ["博物馆"], 0, 800),
        payload([item("guangdong_museum", 1, requested="09:30")]),
        [f("FAIL", "R2.3", 1, 1, "weekly_closed")],
        "广东省博物馆周一无开放时段行，引擎读 closedDay=weekly_closed。",
    ))

    # C03 跨午休
    cases.append(case(
        "C03_LUNCH_SEGMENT", "跨午休时段", "T19 / R2.3 多开放段",
        ["R2.3"], "2026-12-15",
        trip("2026-12-15", ["历史建筑"], 0, 800),
        payload([item("sacred_heart_cathedral", 1, requested="12:30")]),
        [f("FAIL", "R2.3", 1, 1, "")],
        "石室周二 09:00–11:00 / 15:00–17:00 两段，12:30 不落在任一开放段。",
    ))

    # C04 任务书原样本：广东省博物馆 12-13 周日 16:30（P0-1）
    cases.append(case(
        "C04_LAST_ENTRY", "超过停止入场（任务书原样本）", "T3 / R2.3 lastEntry + R2.4 daySpan",
        ["R2.3", "R2.4"], "2026-12-13",
        trip("2026-12-13", ["博物馆"], 0, 800),
        payload([item("guangdong_museum", 1, requested="16:30")]),
        [f("FAIL", "R2.3", 1, 1, ""), f("FAIL", "R2.4", 1, 0, "")],
        "任务书原样本：广东省博物馆周日 09:00–17:00、lastEntry 16:00、时长 120min；"
        "16:30 > lastEntry 且 18:30 > close → R2.3 FAIL；daySpan 09:00–18:30=9h30 > STANDARD 9h → R2.4 FAIL。",
    ))

    # C05 单日总时长超限
    cases.append(case(
        "C05_DAYSPAN_FAIL", "单日跨度超限", "T4/T20 / R2.4 daySpan",
        ["R2.4"], "2026-12-12",
        trip("2026-12-12", ["历史街区", "城市地标"], 0, 800),
        payload([
            item("chenjiaci", 1, requested="10:30"),
            item("yongqingfang", 2),
            item("shamian", 3, mode="WALKING"),
            item("canton_tower", 4, requested="19:00"),
        ]),
        [f("FAIL", "R2.4", 1, 0, "")],
        "组长原违规样本：广州塔 19:00 + 90min，daySpan 11h30 > 9h。",
    ))

    # C06 缺 origin（P1-5 补全）
    cases.append(case(
        "C06_MISSING_ORIGIN", "缺出发地", "R2.4 unknown + MISSING_ORIGIN",
        ["R2.4", "MISSING_ORIGIN"], "2026-12-12",
        trip("2026-12-12", ["历史街区"], 0, 800, origin=False),
        payload([item("chenjiaci", 1, requested="10:30"), item("yongqingfang", 2)]),
        [f("WARN", "MISSING_ORIGIN", 1, 0, "MISSING_ORIGIN"),
         f("UNKNOWN", "R2.3", 1, 1, "PATH_FAILED"),
         f("UNKNOWN", "R2.3", 1, 2, "PATH_FAILED"),
         f("UNKNOWN", "R2.4", 1, 0, "MISSING_ORIGIN")],
        "缺 origin：首段通勤不可判 → 各项 R2.3 PATH_FAILED unknown、R2.4 MISSING_ORIGIN unknown，另有 MISSING_ORIGIN WARN。",
    ))

    # C07 绕行
    cases.append(case(
        "C07_DETOUR", "陈家祠→沙面→广州塔→永庆坊几何绕行", "T5 / R3.1 detour > 1.20",
        ["R3.1"], "2026-12-12",
        trip("2026-12-12", ["历史街区", "城市地标"], 0, 800),
        payload([item("chenjiaci", 1), item("shamian", 2), item("canton_tower", 3), item("yongqingfang", 4)]),
        [f("WARN", "R3.1", 1, 0, "")],
        "4 项交错顺序，固定首点 2-opt 指数≈1.78 > 1.20。",
    ))

    # C08 折返（P1-5 补 R3.1）
    cases.append(case(
        "C08_BACKTRACK", "A→B→A 折返", "T6 / R3.2 backtrack + R3.1 detour",
        ["R3.2", "R3.1"], "2026-12-12",
        trip("2026-12-12", ["博物馆", "历史街区"], 0, 800),
        payload([item("chenjiaci", 1), item("yongqingfang", 2), item("chenjiaci", 3)]),
        [f("WARN", "R3.1", 1, 0, ""), f("WARN", "R3.2", 1, 0, "")],
        "陈家祠→永庆坊→陈家祠：R3.2 折返 WARN（index 2.0），同时 R3.1 绕行 WARN。",
    ))

    # C09 偏好覆盖不足
    cases.append(case(
        "C09_PREFERENCE_MISS", "偏好标签未覆盖", "R4.1 coverage",
        ["R4.1"], "2026-12-12",
        trip("2026-12-12", ["博物馆"], 0, 800),
        payload([item("shamian", 1), item("canton_tower", 2), item("baiyunshan", 3)]),
        [f("WARN", "R4.1", None, 0, "")],
        "tags 要求博物馆，三项 tags 均无博物馆，覆盖率 0 < 0.50。",
    ))

    # C10 预算下界告警
    cases.append(case(
        "C10_BUDGET_WARN", "人均低于预算下界", "R4.2 budgetMin",
        ["R4.2"], "2026-12-12",
        trip("2026-12-12", ["博物馆", "历史街区"], 100, 300),
        payload([item("chenjiaci", 1), item("yongqingfang", 2), item("shamian", 3)]),
        [f("WARN", "R4.2", 1, 0, "")],
        "人均约 7 < budgetMin 100。",
    ))

    # C11 价格缺失（P1-5 补全）
    cases.append(case(
        "C11_BUDGET_UNKNOWN", "价格未知", "R4.2 unknown + UNKNOWN_CATEGORY + R2.3",
        ["R4.2", "UNKNOWN_CATEGORY", "R2.3"], "2026-12-12",
        trip("2026-12-12", ["城市地标"], 0, 800),
        payload([item("test_unknown", 1)]),
        [f("WARN", "UNKNOWN_CATEGORY", 1, 1, ""),
         f("UNKNOWN", "R2.3", 1, 1, "NO_OPEN_PERIOD"),
         f("UNKNOWN", "R4.2", 1, 0, "PRICE_MISSING")],
        "TEST_UNKNOWN 不在知识库：UNKNOWN_CATEGORY WARN、R2.3 NO_OPEN_PERIOD unknown、R4.2 PRICE_MISSING unknown。",
    ))

    # C12 请求时刻早于最早可达（阶段三 R2.2，跳过断言）
    cases.append(case(
        "C12_REQUEST_TIME", "声明时刻早于最早可达", "T13/T14 / R2.2（阶段三）",
        ["R2.2"], "2026-12-12",
        trip("2026-12-12", ["博物馆"], 0, 800),
        payload([item("chenjiaci", 1, requested="09:00")]),
        [],
        "R2.2 阶段二引擎不产出 finding；阶段三接真实通勤后复验，接线时跳过本 case 断言。",
    ))

    # C13 N/A 样本（P0-2）：Day1 1 项、Day2 空日、tags=[]
    cases.append(case(
        "C13_NA_BRANCHES", "N/A 分支全覆盖", "V6_NA / R2.4、R3.1、R3.2、R4.1 N/A",
        ["R2.4", "R3.1", "R3.2", "R4.1"], "2026-12-12",
        trip("2026-12-12", [], 0, 800, days=2),
        payload([item("chenjiaci", 1, 1, "10:30")], two_days=True),
        [f("NA", "R3.1", 1, 0, "LESS_THAN_3_POINTS"),
         f("NA", "R3.2", 1, 0, "LESS_THAN_3_POINTS"),
         f("NA", "R4.1", None, 0, "NO_PREFERENCES"),
         f("PASS", "R2.4", 1, 0, ""),
         f("NA", "R2.3", 2, 0, ""),  # 占位：EmptyDay 由 R2.4/R4.2 处理，R2.3 无项
         f("NA", "R2.4", 2, 0, "EMPTY_DAY"),
         f("NA", "R3.1", 2, 0, "LESS_THAN_3_POINTS"),
         f("NA", "R3.2", 2, 0, "LESS_THAN_3_POINTS"),
         f("NA", "R4.2", 2, 0, "EMPTY_DAY")],
        "Day1 仅 1 项 → R3.1/R3.2 N/A；tags=[] → R4.1 N/A；Day2 空日 → R2.4/R4.2/R3.1/R3.2 N/A。",
    ))

    return cases


# 任务书 V3/V4 点名的必需腿（P2-9）：即使场景未用到也要在 fixture 中出现
REQUIRED_LEGS = [
    ("chenjiaci", "canton_tower"), ("canton_tower", "chenjiaci"),
    ("shamian", "baiyunshan"), ("baiyunshan", "yongqingfang"),
]


def leg_id(key: str, it: dict) -> str:
    """P0-4：用 amapPoiId 作键；测试未知 POI 退名称。"""
    if key == "ORIGIN":
        return "ORIGIN"
    pid = it["amapPoiId"]
    if pid == "TEST_UNKNOWN":
        return "name:" + it["poiName"]
    return pid


def build_commute_fixture(cases: list[dict]) -> dict:
    legs: dict[str, dict] = {}
    def add_leg(from_id: str, to_id: str, from_name: str, to_name: str, minutes: int, mode: str):
        leg_id_str = f"{from_id}>{to_id}"
        if leg_id_str in legs:
            return
        legs[leg_id_str] = {
            "from": from_id, "to": to_id, "fromName": from_name, "toName": to_name,
            "minutes": minutes, "mode": mode,
            "source": "handwritten_fixture_haversine_25kmh_plus5",
        }
    for c in cases:
        origin = c["trip"].get("origin")
        for day in c["trip_input"]["days"]:
            dno = day["dayNo"]
            items = sorted([i for i in c["trip_input"]["items"] if i["dayNo"] == dno], key=lambda i: i["orderNo"])
            prev = ("ORIGIN", "ORIGIN", "广州南站")  # 每天首项按 ORIGIN 起算
            for it in items:
                cur_key = ID_TO_KEY.get(it["amapPoiId"], "test_unknown")
                cur_id = leg_id(cur_key, it)
                if prev is not None and prev[0] != cur_id:
                    add_leg(prev[0], cur_id, prev[2], it["poiName"],
                            commute_minutes(prev[1], cur_key, it["transportMode"]), it["transportMode"])
                prev = (cur_id, cur_key, it["poiName"])
    # P2-9 补任务书必需腿
    for a, b in REQUIRED_LEGS:
        add_leg(POIS[a][0], POIS[b][0], POIS[a][1], POIS[b][1],
                commute_minutes(a, b), "TRANSIT")
    return {
        "_meta": {
            "purpose": "B-2.6 手写通勤 fixture：阶段二无真实路径规划，D 2.7 RuleDataProvider.commuteMinutes 按 amapPoiId 查表",
            "built_by": "B（陈俊铭）", "built_at": "2026-12-10", "units": "minutes",
            "key": "amapPoiId（缺失时退 name:<POI名称>）", "failed_legs": [],
            "caveat": "分钟数由 haversine 直线距离按 TRANSIT 25km/h + 5 分钟候车估算；非高德实测，阶段三换真实路径时替换。"
                      "缺失 leg 返回 null（禁止默认通勤），与 D 2.7 口径一致。",
        },
        "origin": dict(ORIGIN), "legs": list(legs.values()),
    }


def build_tag_mapping() -> dict:
    """P0-3：poiTags 优先 categoryTags；D 2.7 tagsOf 直接读取。"""
    poi_tags = {}
    for key, (pid, name, *_rest) in POIS.items():
        if key == "test_unknown":
            continue
        cat = POIS[key][4]
        poi_tags[pid] = {
            "poiName": name, "categoryRuleKey": cat,
            "poiTags": POIS[key][5], "categoryTags": CATEGORY_TAGS.get(cat, []),
            "resolvedTags": POIS[key][5],  # poiTags 优先
        }
    return {
        "_meta": {
            "purpose": "B-2.6 POI 偏好标签映射：D 2.7 RuleDataProvider.tagsOf 读取，poiTags 优先于 categoryTags",
            "built_by": "B（陈俊铭）", "built_at": "2026-12-10",
            "policy": "poiTags 非空则取 poiTags，否则取 categoryTags；tags 为空时 R4.1 记 N/A",
        },
        "categoryTags": CATEGORY_TAGS,
        "poiTags": poi_tags,
    }


def write_json(name: str, obj: dict) -> None:
    (DATA / name).write_text(json.dumps(obj, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")


def main() -> None:
    cases = build_cases()
    # expected 采用引擎实跑输出（B26Replay），逐条对齐，避免人工推演偏差
    exp_path = DATA / "expected_from_engine.json"
    if exp_path.exists():
        engine_expected = json.load(open(exp_path, encoding="utf-8"))["expected"]
        for c in cases:
            if c["caseId"] in engine_expected:
                c["expected"] = {"findings": engine_expected[c["caseId"]]}
    fixture = build_commute_fixture(cases)
    tags = build_tag_mapping()
    write_json("violation_samples.json", {
        "_meta": {
            "purpose": "阶段二 B-2.6 演示数据包：六条本地规则 + T3/T4/T5/T6/T7/T19/T20 场景",
            "built_by": "B（陈俊铭）", "built_at": "2026-12-10",
            "schema_ref": "docs/openapi.yaml#/components/schemas/TripItemsUpdateReq（trip_input 可回放）",
            "ruleset_version": "1.0.0",
            "expected_format": "契约枚举（PASS/WARN/FAIL/UNKNOWN/NA）+ evidence.reason 码 + itemRef（dayNo/orderNo）",
            "caveat": "石室圣心/赵少昂坐标为演示估算；expected 已按 main 的 ValidationEngine 内存 provider 实跑对齐。",
        },
        "cases": cases,
    })
    write_json("commute_fixture.json", fixture)
    write_json("tag_mapping.json", tags)
    print(f"cases={len(cases)} legs={len(fixture['legs'])} tags={len(tags['poiTags'])}")


if __name__ == "__main__":
    main()
