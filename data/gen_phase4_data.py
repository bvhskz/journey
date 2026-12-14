#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""B-4.6 阶段四数据生成器 —— 替换候选 + 震荡/收敛回测样本（仅标准库）。

产出（全部在 data/ 下）：
  1. replacement_candidates.json —— 每个演示 POI 备 2 个真实高德替换候选
  2. repair_samples.json         —— 修正护栏回测样本（收敛正例 + 震荡坏样本）

数据来源（均取自仓库已核实数据，不编造、不连外网）：
  - 演示行程 7 项：data/demo_trip_input_snapshot.json
  - 25 条 POI 属性（类别/时长/环境/价格）：data/poi_knowledge_25条.csv
  - 候选真实坐标/高德 id/typecode：data/connectivity/phase3_amap_samples.json + demo snapshot
  - 候选开放时段/闭馆日：data/poi_open_period_v3.csv
  - 评分/封顶/字典序/stateHash/≤3 轮护栏口径：详设 §3、§8 + A-4.1 契约 v4

字段口径遵循详设 §8：
  stateHash = sha256(规范 JSON(items 按 dayNo/orderNo 排序，
              每项固定键序 dayNo,orderNo,poiId,requestedStartTime,transportMode，无空格/UTF-8))
  score = round(clamp(100 - ΣcappedPenalty, 0, 100))
  weightedPenalty（未封顶）专供字典序 = Σ WARN/FAIL 的 penalty
  接受字典序：(failCount, weightedPenalty, -score) 严格变小才接受，否则回滚

用法： python data/gen_phase4_data.py
"""

from __future__ import annotations

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
D = ROOT / "data"
CHECKED = "2026-12-14"

# ---------------------------------------------------------------- 惩罚表/护栏常量
PENALTY = {
    "R1.1": 18, "R1.2": 5, "R2.1": 4, "R2.2": 12, "R2.3": 12, "R2.4": 10,
    "R3.1": 5, "R3.2": 3, "R4.1": 3, "R4.2": 4, "W1": 4, "UNKNOWN_CATEGORY": 2,
}
TRIP_RULES = ["R4.1", "R4.2"]  # trip 级规则：整个 trip 最多计 1 次
MAX_ITERATIONS = 3
ACTION_PRIORITY = [
    "REPLACE_POI", "MOVE_TO_OPEN", "RESCHEDULE_BY_COMMUTE", "REOPTIMIZE_ROUTE",
    "DELETE_ITEM", "ADD_PREFERENCE", "SWAP_FOR_WEATHER",
]
AUTO_ACTIONS = ["REPLACE_POI", "MOVE_TO_OPEN", "REOPTIMIZE_ROUTE", "DELETE_ITEM"]

# 演示行程内的 7 个 POI：候选不得与其重复
DEMO_IDS = {"B00140B59N", "B0IUPDSJHU", "B0FFHOSSGH", "B00140WBI1",
            "B00140U6L3", "B00140USZS", "B0014014AD"}

# ---------------------------------------------------------------- 候选（真实高德 POI，坐标已核实）
# 有实测坐标且不在演示行程内的候选池：
#   museum_art     : 广东美术馆 B00140BDXJ / 广州艺术博物院 B0FFKIQ1AR / 黄埔军校旧址 B001408FD2
#   historic_street: 荔枝湾 B00141SCP5 / 新河浦 B0IBSSLU04
#   temple_tower   : 六榕寺 B00140U00B / 石室圣心 B00140UHIZ(坐标演示估算，标注)
#   garden_park    : 流花湖公园 B00140UFB8 / 海心沙 B00140W60B
AMAP_SRC = "高德实测（phase3_amap_samples.json / demo_trip_input_snapshot.json，2026-12-08~11）"
OPEN_SRC = "官网/政府 portal（poi_open_period_v3.csv，核实 2026-12-11）"


def cand(rank, poi_id, name, cat, lng, lat, dur, env, pmin, pmax, closed, source,
         coord_note="高德实测坐标", verify_note=""):
    return {
        "rank": rank,
        "amapPoiId": poi_id,
        "name": name,
        "city": "广州",
        "categoryRuleKey": cat,
        "lng": lng,
        "lat": lat,
        "coordSource": coord_note,
        "durationMin": dur,
        "environment": env,
        "priceMin": pmin,
        "priceMax": pmax,
        "closedWeekdays": closed,
        "source": source,
        "verify": {
            "r11": "PASS",
            "r12": "PASS",
            "note": verify_note or "同城同类正式名；替换后 item.name 用本 name，R1.1 相似度=1，R1.2 广州同城 PASS",
        },
    }


CANDIDATES = [
    {
        "target": {"dayNo": 1, "orderNo": 1, "poiId": "B00140B59N", "poiName": "陈家祠",
                   "categoryRuleKey": "museum_art", "mustVisit": True, "fixedBooking": False},
        "eligibility": {"replaceable": True, "deletable": False,
                        "note": "mustVisit：可替换、不可删除（详设 R2.4 删项约束）"},
        "candidates": [
            cand(1, "B00140BDXJ", "广东美术馆", "museum_art", 113.307228, 23.107950,
                 120, "INDOOR", None, None, [1], AMAP_SRC + "；时段 " + OPEN_SRC),
            cand(2, "B0FFKIQ1AR", "广州艺术博物院", "museum_art", 113.326168, 23.101076,
                 120, "INDOOR", None, None, [1], AMAP_SRC + "；时段 " + OPEN_SRC),
        ],
    },
    {
        "target": {"dayNo": 1, "orderNo": 2, "poiId": "B0IUPDSJHU", "poiName": "永庆坊",
                   "categoryRuleKey": "historic_street", "mustVisit": False, "fixedBooking": False},
        "eligibility": {"replaceable": True, "deletable": True, "note": "非必去非固定：四类动作均可用"},
        "candidates": [
            cand(1, "B00141SCP5", "荔枝湾", "historic_street", 113.235137, 23.119583,
                 90, "OUTDOOR", 0, 0, [], AMAP_SRC + "；时段 " + OPEN_SRC),
            cand(2, "B0IBSSLU04", "新河浦历史街区", "historic_street", 113.297486, 23.120275,
                 90, "OUTDOOR", 0, 0, [], AMAP_SRC + "；时段 " + OPEN_SRC),
        ],
    },
    {
        "target": {"dayNo": 1, "orderNo": 3, "poiId": "B0FFHOSSGH", "poiName": "沙面",
                   "categoryRuleKey": "historic_street", "mustVisit": False, "fixedBooking": False},
        "eligibility": {"replaceable": True, "deletable": True, "note": "非必去非固定：四类动作均可用"},
        "candidates": [
            cand(1, "B0IBSSLU04", "新河浦历史街区", "historic_street", 113.297486, 23.120275,
                 90, "OUTDOOR", 0, 0, [], AMAP_SRC + "；时段 " + OPEN_SRC),
            cand(2, "B00141SCP5", "荔枝湾", "historic_street", 113.235137, 23.119583,
                 90, "OUTDOOR", 0, 0, [], AMAP_SRC + "；时段 " + OPEN_SRC),
        ],
    },
    {
        "target": {"dayNo": 1, "orderNo": 4, "poiId": "B00140WBI1", "poiName": "广州塔",
                   "categoryRuleKey": "temple_tower", "mustVisit": True, "fixedBooking": True},
        "eligibility": {"replaceable": False, "deletable": False,
                        "note": "fixedBooking=true 固定预约：M5 自动修正不得替换/删除；下列候选仅作人工降级建议（需重新预约）"},
        "candidates": [
            cand(1, "B00140U00B", "六榕寺", "temple_tower", 113.260083, 23.127887,
                 45, "OUTDOOR", 0, 0, [], AMAP_SRC + "；时段 " + OPEN_SRC,
                 "高德实测坐标"),
            cand(2, "B00140UHIZ", "石室圣心大教堂", "temple_tower", 113.251000, 23.118000,
                 60, "INDOOR", 0, 0, None, AMAP_SRC,
                 "演示估算坐标（见 violation_samples.json），非高德实测；仅人工降级建议，需人工重新预约",
                 "仅人工降级建议；开放时段未核实，D 运行时查表，不得当作全天开放"),
        ],
    },
    {
        "target": {"dayNo": 2, "orderNo": 1, "poiId": "B00140U6L3", "poiName": "广东省博物馆",
                   "categoryRuleKey": "museum_art", "mustVisit": True, "fixedBooking": False},
        "eligibility": {"replaceable": True, "deletable": False, "note": "mustVisit：可替换、不可删除"},
        "candidates": [
            cand(1, "B001408FD2", "黄埔军校旧址", "museum_art", 113.424710, 23.086062,
                 120, "INDOOR", None, None, None, AMAP_SRC,
                 "高德实测坐标", "高德实测坐标；开放时段未核实，D 运行时查表"),
            cand(2, "B00140BDXJ", "广东美术馆", "museum_art", 113.307228, 23.107950,
                 120, "INDOOR", None, None, [1], AMAP_SRC + "；时段 " + OPEN_SRC),
        ],
    },
    {
        "target": {"dayNo": 2, "orderNo": 2, "poiId": "B00140USZS", "poiName": "南越王博物院",
                   "categoryRuleKey": "museum_art", "mustVisit": False, "fixedBooking": False},
        "eligibility": {"replaceable": True, "deletable": True, "note": "非必去非固定：四类动作均可用"},
        "candidates": [
            cand(1, "B0FFKIQ1AR", "广州艺术博物院", "museum_art", 113.326168, 23.101076,
                 120, "INDOOR", None, None, [1], AMAP_SRC + "；时段 " + OPEN_SRC),
            cand(2, "B001408FD2", "黄埔军校旧址", "museum_art", 113.424710, 23.086062,
                 120, "INDOOR", None, None, None, AMAP_SRC,
                 "高德实测坐标", "高德实测坐标；开放时段未核实，D 运行时查表"),
        ],
    },
    {
        "target": {"dayNo": 2, "orderNo": 3, "poiId": "B0014014AD", "poiName": "白云山",
                   "categoryRuleKey": "garden_park", "mustVisit": False, "fixedBooking": False},
        "eligibility": {"replaceable": True, "deletable": True, "note": "非必去非固定：四类动作均可用"},
        "candidates": [
            cand(1, "B00140UFB8", "流花湖公园", "garden_park", 113.251095, 23.137289,
                 90, "OUTDOOR", 0, 0, [], AMAP_SRC + "；时段 " + OPEN_SRC),
            cand(2, "B00140W60B", "海心沙", "garden_park", 113.325151, 23.111694,
                 90, "OUTDOOR", 0, 0, [], AMAP_SRC + "；时段 " + OPEN_SRC),
        ],
    },
]

# ---------------------------------------------------------------- 回测样本
def it(day, order, poi, start, mode="TRANSIT"):
    return {"dayNo": day, "orderNo": order, "poiId": poi,
            "requestedStartTime": start, "transportMode": mode}


def base_items(overrides=None):
    """演示行程 7 项基线；overrides: (dayNo,orderNo) -> poiId/requestedStartTime。"""
    rows = [
        it(1, 1, "B00140B59N", "10:30"),
        it(1, 2, "B0IUPDSJHU", None),
        it(1, 3, "B0FFHOSSGH", None),
        it(1, 4, "B00140WBI1", "16:00"),
        it(2, 1, "B00140U6L3", None),
        it(2, 2, "B00140USZS", None),
        it(2, 3, "B0014014AD", None),
    ]
    overrides = overrides or {}
    for x in rows:
        o = overrides.get((x["dayNo"], x["orderNo"]))
        if o:
            x.update(o)
    return rows


def f(rule, level, day, order):
    return {"ruleCode": rule, "level": level, "dayNo": day, "orderNo": order}


SAMPLES = [
    {
        "caseId": "REPAIR-01",
        "name": "基线→替换→收敛（正例）",
        "purpose": "T8/T10：基线分经 REPLACE_POI 一轮收敛，score 单调不降",
        "baseline": {
            "items": base_items({(1, 1): {"poiId": "UNVERIFIED_PLACEHOLDER"}}),
            "findings": [f("R1.1", "FAIL", 1, 1)],
        },
        "iterations": [
            {
                "iteration": 1, "actionCode": "REPLACE_POI",
                "targetItem": {"dayNo": 1, "orderNo": 1},
                "itemsAfter": base_items({(1, 1): {"poiId": "B00140BDXJ"}}),
                "findingsAfter": [f("R1.1", "PASS", 1, 1)],
            },
        ],
        "expected": {"status": "CONVERGED", "iterations": 1, "finalScore": 100},
    },
    {
        "caseId": "REPAIR-02",
        "name": "字典序不改善→回滚→再修正收敛",
        "purpose": "T8：wp 上升的动作被回滚；随后可接受动作继续，3 轮内收敛",
        "baseline": {
            "items": base_items(),
            "findings": [f("R1.1", "FAIL", 1, 1), f("R2.2", "FAIL", 1, 3)],
        },
        "iterations": [
            {
                "iteration": 1, "actionCode": "REPLACE_POI",
                "targetItem": {"dayNo": 1, "orderNo": 1},
                "itemsAfter": base_items({(1, 1): {"poiId": "B00140BDXJ"}}),
                "findingsAfter": [f("R1.1", "FAIL", 1, 1), f("R2.2", "FAIL", 1, 3),
                                  f("R3.1", "WARN", 1, 0)],
            },
            {
                "iteration": 2, "actionCode": "REPLACE_POI",
                "targetItem": {"dayNo": 1, "orderNo": 1},
                "itemsAfter": base_items({(1, 1): {"poiId": "B0FFKIQ1AR"}}),
                "findingsAfter": [f("R1.1", "PASS", 1, 1), f("R2.2", "FAIL", 1, 3)],
            },
            {
                "iteration": 3, "actionCode": "RESCHEDULE_BY_COMMUTE",
                "targetItem": {"dayNo": 1, "orderNo": 3},
                "itemsAfter": base_items({(1, 1): {"poiId": "B0FFKIQ1AR"},
                                          (1, 3): {"requestedStartTime": "05:30"}}),
                "findingsAfter": [f("R1.1", "PASS", 1, 1), f("R2.2", "PASS", 1, 3)],
            },
        ],
        "expected": {"status": "CONVERGED", "iterations": 3, "finalScore": 100},
    },
    {
        "caseId": "OSC-01",
        "name": "stateHash 重复状态→回滚并停止",
        "purpose": "T8/T10 护栏：动作产生历史出现过的 stateHash，立即回滚并不收敛",
        "baseline": {
            "items": base_items({(1, 1): {"poiId": "B00140BDXJ"}}),
            "findings": [f("R2.3", "FAIL", 1, 1), f("R3.1", "WARN", 1, 0)],
        },
        "iterations": [
            {
                "iteration": 1, "actionCode": "REPLACE_POI",
                "targetItem": {"dayNo": 1, "orderNo": 1},
                "itemsAfter": base_items({(1, 1): {"poiId": "B0FFKIQ1AR"}}),
                "findingsAfter": [f("R2.3", "FAIL", 1, 1)],
            },
            {
                "iteration": 2, "actionCode": "REPLACE_POI",
                "targetItem": {"dayNo": 1, "orderNo": 1},
                "itemsAfter": base_items({(1, 1): {"poiId": "B00140BDXJ"}}),
                "findingsAfter": [f("R2.3", "FAIL", 1, 1), f("R3.1", "WARN", 1, 0)],
            },
        ],
        "expected": {"status": "NOT_CONVERGED", "reason": "REPEATED_STATE", "iterations": 2},
    },
    {
        "caseId": "OSC-02",
        "name": "超过 3 轮→not_converged",
        "purpose": "T8/T10 护栏：每轮字典序可接受但 fail 未清零，第 3 轮后仍有 fail → not_converged",
        "baseline": {
            "items": base_items(),
            "findings": [f("R1.1", "FAIL", 1, 1), f("R2.2", "FAIL", 1, 2),
                         f("R2.2", "FAIL", 1, 3), f("R2.3", "FAIL", 2, 2)],
        },
        "iterations": [
            {
                "iteration": 1, "actionCode": "REPLACE_POI",
                "targetItem": {"dayNo": 1, "orderNo": 1},
                "itemsAfter": base_items({(1, 1): {"poiId": "B00140BDXJ"}}),
                "findingsAfter": [f("R2.2", "FAIL", 1, 2), f("R2.2", "FAIL", 1, 3),
                                  f("R2.3", "FAIL", 2, 2)],
            },
            {
                "iteration": 2, "actionCode": "REPLACE_POI",
                "targetItem": {"dayNo": 1, "orderNo": 2},
                "itemsAfter": base_items({(1, 1): {"poiId": "B00140BDXJ"},
                                          (1, 2): {"poiId": "B00141SCP5"}}),
                "findingsAfter": [f("R2.2", "FAIL", 1, 3), f("R2.3", "FAIL", 2, 2)],
            },
            {
                "iteration": 3, "actionCode": "REPLACE_POI",
                "targetItem": {"dayNo": 1, "orderNo": 3},
                "itemsAfter": base_items({(1, 1): {"poiId": "B00140BDXJ"},
                                          (1, 2): {"poiId": "B00141SCP5"},
                                          (1, 3): {"poiId": "B0IBSSLU04"}}),
                "findingsAfter": [f("R2.3", "FAIL", 2, 2)],
            },
        ],
        "expected": {"status": "NOT_CONVERGED", "reason": "MAX_ITERATIONS", "iterations": 3},
    },
]


def write_json(name, obj):
    (D / name).write_text(json.dumps(obj, ensure_ascii=False, indent=2) + "\n",
                          encoding="utf-8", newline="\n")


def main():
    # 自校验：7 目标 × 2 候选、同类、坐标非空、候选不在演示行程内
    assert len(CANDIDATES) == 7
    for t in CANDIDATES:
        assert len(t["candidates"]) == 2, t["target"]
        for c in t["candidates"]:
            assert c["amapPoiId"] != t["target"]["poiId"], c
            assert c["amapPoiId"] not in DEMO_IDS, c
            assert c["categoryRuleKey"] == t["target"]["categoryRuleKey"], c
            assert c["lng"] and c["lat"], c
    all_cand = [c["amapPoiId"] for t in CANDIDATES for c in t["candidates"]]

    write_json("replacement_candidates.json", {
        "_meta": {
            "purpose": "B-4.6 阶段四：每个演示 POI 备 2 个真实高德替换候选（供 A 的 RepairPlanner / D 的 repair 流程消费）",
            "built_by": "B（陈俊铭）", "built_at": CHECKED, "ruleset_version": "1.0.0",
            "schema": "target{dayNo,orderNo,poiId,poiName,categoryRuleKey,mustVisit,fixedBooking} + "
                      "eligibility{replaceable,deletable,note} + candidates[2]{amapPoiId,name,city,"
                      "categoryRuleKey,lng,lat,coordSource,durationMin,environment,priceMin,priceMax,"
                      "closedWeekdays,source,verify}",
            "constraints": [
                "候选均为真实高德 POI，坐标/id 取自仓库已核实数据；同类同城，替换后 R1.1/R1.2 预期 PASS",
                "候选不在演示行程 7 项内；候选池可被多个目标复用（同一真实 POI 可作多处替换）",
                "mustVisit：可替换、不可删除；fixedBooking：自动修正不得替换/删除，候选仅人工降级建议",
                "closedWeekdays=null 表示本次未核实闭馆日，D 运行时查 poi_open_period_v3.csv，不得当作全天开放",
                "coordSource 标注为演示估算者（石室圣心）仅用于人工降级建议，不进自动替换计算",
            ],
            "total": {"targets": len(CANDIDATES), "candidates": len(all_cand)},
        },
        "targets": CANDIDATES,
    })

    write_json("repair_samples.json", {
        "_meta": {
            "purpose": "B-4.6 阶段四：修正闭环与护栏回测样本（收敛正例 + 震荡坏样本）",
            "built_by": "B（陈俊铭）", "built_at": CHECKED, "ruleset_version": "1.0.0",
            "baseline_source": "demo_trip_input_snapshot.json（7 项演示行程）；findings 由 B-2.6 违规样本口径构造",
            "penaltyTable": PENALTY, "tripRules": TRIP_RULES,
            "maxIterations": MAX_ITERATIONS, "actionPriority": ACTION_PRIORITY,
            "autoExecutableActions": AUTO_ACTIONS,
            "rules": {
                "cappedPenalty": "同规则同日≤2；trip 级规则≤1；WARN/FAIL 才扣，UNKNOWN/NA/PASS 不扣",
                "score": "round(clamp(100 - ΣcappedPenalty, 0, 100))",
                "weightedPenalty": "Σ WARN/FAIL 的 penalty（不封顶），仅供字典序，不参与评分",
                "accept": "字典序 (failCount, weightedPenalty, -score) 严格变小才接受，否则回滚",
                "stateHash": "sha256(规范 JSON：items 按 dayNo/orderNo 排序，每项固定键序 "
                             "dayNo,orderNo,poiId,requestedStartTime,transportMode，无空格/UTF-8)；命中历史即回滚停止",
                "status": "failCount=0 → CONVERGED；stateHash 重复 → NOT_CONVERGED(REPEATED_STATE)；"
                          "轮数>3 仍 fail → NOT_CONVERGED(MAX_ITERATIONS)",
            },
            "note": "样本只描述『动作后的状态与 findings』，不含引擎实现；由 data/phase4_backtest.py "
                    "与 B46Replay.java 以同一参考模型 replay 并断言 expected，CI 真实执行。",
        },
        "samples": SAMPLES,
    })
    print("B-4.6 data generated: replacement_candidates.json, repair_samples.json")


if __name__ == "__main__":
    main()
