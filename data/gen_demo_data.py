#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""B-2.6 演示数据包生成脚本（可复算）。

输出：
  data/demo_commute_fixture.json  手写通勤 fixture（D 2.7 RuleDataProvider 直接读取）
  data/demo_cases.json            演示场景包（六条规则 + T3/T4/T5/T6/T7/T19/T20）

口径：
  - POI 坐标前 7 个来自 B-2.2 高德实测快照；石室圣心/赵少昂为演示估算坐标（已在 fixture 中标注）。
  - 通勤分钟为 haversine 直线距离按 TRANSIT 25km/h + 5 分钟候车换算，非高德实测。
  - duration/价格/categoryRuleKey 与 poi_knowledge_15条.csv 对齐。
  - requestedStartTime 与开放时段/闭馆日与 poi_open_period_15点.csv 对齐。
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
        "dayNo": day,
        "orderNo": order,
        "amapPoiId": pid,
        "poiName": name,
        "lng": lng,
        "lat": lat,
        "transportMode": mode,
        "fixedBooking": fixed,
        "mustVisit": must,
    }
    if requested:
        out["requestedStartTime"] = requested
    return out


def trip(date: str, tags: list[str], bmin: int, bmax: int,
         origin: bool = True, pace: str = "STANDARD") -> dict:
    return {
        "destinationCity": "广州",
        "startDate": date,
        "days": 1,
        "pace": pace,
        "budgetMin": bmin,
        "budgetMax": bmax,
        "tags": tags,
        "origin": dict(ORIGIN) if origin else None,
        "transportMode": "TRANSIT",
    }


def payload(items: list[dict], day_start: str = "09:00") -> dict:
    return {
        "days": [{"dayNo": 1, "dayStartTime": day_start}],
        "items": items,
        "lock": True,
    }


def case(case_id: str, name: str, purpose: str, rules: list[str], date: str,
         t: dict, p: dict, expected: dict, notes: str = "") -> dict:
    hints = {}
    for it in p["items"]:
        k = ID_TO_KEY.get(it["amapPoiId"])
        if k and k in POIS:
            hints[it["amapPoiId"]] = {
                "categoryRuleKey": POIS[k][4],
                "tags": POIS[k][5],
                "coordSource": POIS[k][6],
            }
    return {
        "caseId": case_id,
        "name": name,
        "purpose": purpose,
        "rules": rules,
        "date": date,
        "trip": t,
        "trip_input": p,
        "expected": expected,
        "engine_hints": hints,
        "notes": notes,
    }


def expected(levels: dict[str, str], reasons: dict[str, str] | None = None) -> dict:
    reasons = reasons or {}
    return {
        "findings": [
            {"ruleCode": code, "level": level, "reason": reasons.get(code, "")}
            for code, level in levels.items()
        ]
    }


def build_cases() -> list[dict]:
    all_rules = ["R2.3", "R2.4", "R3.1", "R3.2", "R4.1", "R4.2"]
    cases = []

    # C01 全 pass 基线（两日游，沿用 B-2.2 已修正快照）
    c1 = case(
        "C01_BASE_PASS", "两日游全 pass 基线", "T7 / 六条规则全绿",
        all_rules, "2026-12-12",
        {
            "destinationCity": "广州", "startDate": "2026-12-12", "days": 2,
            "pace": "STANDARD", "budgetMin": 0, "budgetMax": 800,
            "tags": ["博物馆", "历史街区", "城市地标"],
            "origin": dict(ORIGIN), "transportMode": "TRANSIT",
        },
        {
            "days": [
                {"dayNo": 1, "dayStartTime": "09:00"},
                {"dayNo": 2, "dayStartTime": "09:00"},
            ],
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
        expected({r: "pass" for r in all_rules}),
        "B-2.2 快照终版；周末避开闭馆。按 0 通勤下界 Day2 约 7h20；按 2.6 通勤 fixture 实算 Day1 8h30、Day2 8h22，均 < 9h。",
    )
    cases.append(c1)

    # C02 周一闭馆
    cases.append(case(
        "C02_CLOSED_MONDAY", "周一闭馆馆", "T3 / R2.3 closedDay",
        ["R2.3"], "2026-12-14",
        trip("2026-12-14", ["博物馆"], 0, 800),
        payload([item("guangdong_museum", 1, requested="09:30")]),
        expected({"R2.3": "fail"}, {"R2.3": "closedDay=1（周一闭馆），09:30 落入闭馆日"}),
        "广东省博物馆周一无开放时段行，引擎读 closedDay。",
    ))

    # C03 跨午休
    cases.append(case(
        "C03_LUNCH_SEGMENT", "跨午休时段", "T19 / R2.3 多开放段",
        ["R2.3"], "2026-12-15",
        trip("2026-12-15", ["历史建筑"], 0, 800),
        payload([item("sacred_heart_cathedral", 1, requested="12:30")]),
        expected({"R2.3": "fail"}, {"R2.3": "周二 11:00–15:00 午休，12:30–13:30 不落在任一开放段"}),
        "石室周二至周五 09:00–11:00 / 15:00–17:00 两段。",
    ))

    # C04 超 lastEntry
    cases.append(case(
        "C04_LAST_ENTRY", "超过停止入场", "R2.3 lastEntry",
        ["R2.3"], "2026-12-12",
        trip("2026-12-12", ["博物馆"], 0, 800),
        payload([item("chenjiaci", 1, requested="17:15")]),
        expected({"R2.3": "fail"}, {"R2.3": "陈家祠 lastEntry=17:00，17:15 晚于 lastEntry 17:00（start > lastEntry）"}),
        "陈家祠 09:00–17:30，lastEntry 17:00。R2.3 判定口径为 start ≤ lastEntry，16:30 会因 start 未超 lastEntry 而 pass，故改用 17:15 触发违规。",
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
        expected({"R2.4": "fail"}, {"R2.4": "daySpan 11h30 > STANDARD 9h"}),
        "组长原违规样本：广州塔 19:00 + 90min。",
    ))

    # C06 缺 origin → R2.4 unknown
    cases.append(case(
        "C06_MISSING_ORIGIN", "缺出发地", "R2.4 unknown (MISSING_ORIGIN)",
        ["R2.4"], "2026-12-12",
        trip("2026-12-12", ["历史街区"], 0, 800, origin=False),
        payload([item("chenjiaci", 1, requested="10:30"), item("yongqingfang", 2)]),
        expected({"R2.4": "unknown"}, {"R2.4": "MISSING_ORIGIN，首段通勤未知，daySpan 不可判定"}),
        "unknown 不扣分，带原因码。",
    ))

    # C07 绕行指数 > 1.20
    cases.append(case(
        "C07_DETOUR", "陈家祠→沙面→广州塔→永庆坊几何绕行", "T5 / R3.1 detour > 1.20",
        ["R3.1"], "2026-12-12",
        trip("2026-12-12", ["历史街区", "城市地标"], 0, 800),
        payload([
            item("chenjiaci", 1),
            item("shamian", 2),
            item("canton_tower", 3),
            item("yongqingfang", 4),
        ]),
        expected({"R3.1": "warn"}, {"R3.1": "固定首点 2-opt 指数≈1.78 > 1.20 阈值"}),
        "4 项交错顺序；按引擎口径（相邻项直线距离、固定首点 2-opt）实算指数 1.78。",
    ))

    # C08 折返 A→B→A
    cases.append(case(
        "C08_BACKTRACK", "A→B→A 折返", "T6 / R3.2 backtrack",
        ["R3.2"], "2026-12-12",
        trip("2026-12-12", ["博物馆", "历史街区"], 0, 800),
        payload([
            item("chenjiaci", 1),
            item("yongqingfang", 2),
            item("chenjiaci", 3),
        ]),
        expected({"R3.2": "warn"}, {"R3.2": "陈家祠→永庆坊→陈家祠，构成 A→B→A"}),
        "重复 POI 用于演示折返，非真实推荐行程。",
    ))

    # C09 偏好覆盖不足
    cases.append(case(
        "C09_PREFERENCE_MISS", "偏好标签未覆盖", "R4.1 coverage",
        ["R4.1"], "2026-12-12",
        trip("2026-12-12", ["博物馆"], 0, 800),
        payload([
            item("shamian", 1),
            item("canton_tower", 2),
            item("baiyunshan", 3),
        ]),
        expected({"R4.1": "warn"}, {"R4.1": "tags 要求博物馆，三项 tags 均无博物馆，覆盖率 0"}),
        "item.tags 已随包提供，D 2.7 直接映射到 PlanItem.tags。",
    ))

    # C10 预算下界告警
    cases.append(case(
        "C10_BUDGET_WARN", "人均低于预算下界", "R4.2 budgetMin",
        ["R4.2"], "2026-12-12",
        trip("2026-12-12", ["博物馆", "历史街区"], 100, 300),
        payload([
            item("chenjiaci", 1),
            item("yongqingfang", 2),
            item("shamian", 3),
        ]),
        expected({"R4.2": "warn"}, {"R4.2": "人均约 10 < budgetMin 100"}),
        "组长复核清单指出的 Day2 场景，独立成样本。",
    ))

    # C11 价格缺失 → unknown
    cases.append(case(
        "C11_BUDGET_UNKNOWN", "价格未知", "R4.2 unknown (PRICE_MISSING)",
        ["R4.2"], "2026-12-12",
        trip("2026-12-12", ["城市地标"], 0, 800),
        payload([item("test_unknown", 1)]),
        expected({"R4.2": "unknown"}, {"R4.2": "TEST_UNKNOWN 不在 poi_knowledge，priceOf=null"}),
        "unknown 不扣分，带原因码。",
    ))

    # C12 请求时刻早于最早可达
    cases.append(case(
        "C12_REQUEST_TIME", "声明时刻早于最早可达", "T13/T14 / R2.2",
        ["R2.2"], "2026-12-12",
        trip("2026-12-12", ["博物馆"], 0, 800),
        payload([item("chenjiaci", 1, requested="09:00")]),
        expected({"R2.2": "fail"}, {"R2.2": "earliest≈09:53（通勤 43 + buffer 10），requested 09:00 < earliest"}),
        "R2.2 属联网/时刻规则，阶段二先备样本，阶段三接真实通勤后复验。",
    ))

    return cases


def build_commute_fixture(cases: list[dict]) -> dict:
    legs: dict[str, dict] = {}
    for c in cases:
        origin = c["trip"].get("origin")
        for day in c["trip_input"]["days"]:
            dno = day["dayNo"]
            items = sorted(
                [i for i in c["trip_input"]["items"] if i["dayNo"] == dno],
                key=lambda i: i["orderNo"],
            )
            prev_key = "ORIGIN" if origin else None
            for it in items:
                cur_key = ID_TO_KEY.get(it["amapPoiId"], "test_unknown")
                if prev_key is None:
                    prev_key = cur_key
                    continue
                leg_id = f"{prev_key}>{cur_key}"
                if leg_id not in legs:
                    a = ORIGIN if prev_key == "ORIGIN" else POIS[prev_key]
                    legs[leg_id] = {
                        "from": prev_key,
                        "to": cur_key,
                        "fromName": "广州南站" if prev_key == "ORIGIN" else POIS[prev_key][1],
                        "toName": POIS[cur_key][1],
                        "minutes": commute_minutes(prev_key, cur_key, it["transportMode"]),
                        "mode": it["transportMode"],
                        "source": "handwritten_fixture_haversine_25kmh_plus5",
                    }
                prev_key = cur_key
    return {
        "_meta": {
            "purpose": "B-2.6 手写通勤 fixture：阶段二无真实路径规划，D 2.7 RuleDataProvider.commuteMinutes 直接查表",
            "built_by": "B（陈俊铭）",
            "built_at": "2026-12-10",
            "units": "minutes",
            "default_commute_min": 15,
            "failed_legs": [],
            "caveat": "分钟数由 haversine 直线距离按 TRANSIT 25km/h + 5 分钟候车估算；非高德实测，阶段三换真实路径时替换。",
        },
        "origin": dict(ORIGIN),
        "legs": list(legs.values()),
    }


def main() -> None:
    cases = build_cases()
    fixture = build_commute_fixture(cases)
    (DATA / "demo_cases.json").write_text(
        json.dumps({
            "_meta": {
                "purpose": "阶段二 B-2.6 演示数据包：六条本地规则 + T3/T4/T5/T6/T7/T19/T20 场景",
                "built_by": "B（陈俊铭）",
                "built_at": "2026-12-10",
                "schema_ref": "docs/openapi.yaml#/components/schemas/TripItemsUpdateReq（trip_input 可回放）",
                "ruleset_version": "1.0.0",
                "caveat": "石室圣心/赵少昂坐标为演示估算；expected 为按详设口径人工推演，待 D 2.7 接线后回测。",
                "engine_hints": "每个 case 的 engine_hints 给出 item 的 categoryRuleKey/tags/coordSource，供 D 2.7 构造 PlanItem；trip_input 严格符合契约 v2，可直接回放 PUT /api/trips/{id}/items。",
            },
            "cases": cases,
        }, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    (DATA / "demo_commute_fixture.json").write_text(
        json.dumps(fixture, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(f"cases={len(cases)} legs={len(fixture['legs'])}")


if __name__ == "__main__":
    main()
