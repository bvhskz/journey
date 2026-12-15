#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""B-4.6 阶段四数据生成器（PR #37 返修版，按 A 的《B-4.6 验收返修清单》2026-12-14 整改）。

产出（全部在 data/ 下，仅标准库、不联网、不连 DB）：
  1. replacement_candidates.json —— 每个演示 POI 2 个真实高德替换候选（补 poiKey / 开放覆盖 / closedWeekdays）
  2. repair_samples.json         —— 契约结构回测样本（6 条收敛/护栏 + 逐轮轨迹断言）

返修对应（详见 docs/b-handover/B-4.6-交付说明.md）：
  P0-2  MVP 四动作白名单：AUTO_ACTIONS；非 MVP 动作仅建议、不进入自动迭代；REPAIR-02 重设计
  P0-3  TRIP_RULES 仅 R4.1；R4.2 按 (rule, day) 计数；新增 R42-01 跨天封顶样本
  P0-4  items/findings 用契约结构（TripItemInput / Finding），含 days/origin
  P1-1  候选补 poiKey；closedWeekdays 由本地 CSV 自动推导；开放覆盖校验
  P1-2  stateHash 规范显式写入 _meta.rules.stateHashKeys，待 A 的 ConvergenceGuard 对齐
  P1-3  expected 含逐轮轨迹 trace（before/after/accepted/reason）

用法： python data/gen_phase4_data.py
"""

from __future__ import annotations

import csv
import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
D = ROOT / "data"
CHECKED = "2026-12-14"
RULESET = "1.0.0"

# ---------------------------------------------------------------- 评分/护栏常量
PENALTY = {
    "R1.1": 18, "R1.2": 5, "R2.1": 4, "R2.2": 12, "R2.3": 12, "R2.4": 10,
    "R3.1": 5, "R3.2": 3, "R4.1": 3, "R4.2": 4, "W1": 4, "UNKNOWN_CATEGORY": 2,
}
TRIP_RULES = ["R4.1"]  # P0-3：仅 R4.1 为 trip 级；R4.2 按 (rule, day) 计
MAX_ITERATIONS = 3
ACTION_PRIORITY = [
    "REPLACE_POI", "MOVE_TO_OPEN", "RESCHEDULE_BY_COMMUTE", "REOPTIMIZE_ROUTE",
    "DELETE_ITEM", "ADD_PREFERENCE", "SWAP_FOR_WEATHER",
]
AUTO_ACTIONS = ["REPLACE_POI", "MOVE_TO_OPEN", "REOPTIMIZE_ROUTE", "DELETE_ITEM"]  # P0-2 MVP 白名单
STATE_HASH_KEYS = ["dayNo", "orderNo", "amapPoiId", "requestedStartTime", "transportMode"]  # P1-2
COUNTED = {"WARN", "FAIL"}

DEMO_IDS = {"B00140B59N", "B0IUPDSJHU", "B0FFHOSSGH", "B00140WBI1",
            "B00140U6L3", "B00140USZS", "B0014014AD"}


# ---------------------------------------------------------------- 本地 CSV（不联网）
def read_csv(name):
    with (D / name).open(encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


POI_ROWS = read_csv("poi_knowledge_25条.csv")
POI_KEY_BY_ID = {r["amap_poi_id"]: r["poi_key"] for r in POI_ROWS}

# B-4.6 补修：tags 来源策略与生产 TagMapping.tagsOf 一致（poiTags 优先 → categoryTags → []）
TAG_MAP = json.loads((D / "tag_mapping.json").read_text(encoding="utf-8"))
POI_TAGS = TAG_MAP.get("poiTags", {})
CATEGORY_TAGS = TAG_MAP.get("categoryTags", {})


def tags_for(poi_id, cat):
    """标签取值：poiTags 非空取 poiTags，否则按 categoryRuleKey 取 categoryTags，皆空为 []。"""
    by_poi = POI_TAGS.get(poi_id)
    if by_poi:
        return list(by_poi)
    by_cat = CATEGORY_TAGS.get(cat)
    if by_cat:
        return list(by_cat)
    return []


OPEN_WD = {}
for _f in ("poi_open_period_v3.csv", "poi_open_period_15点.csv"):
    for _r in read_csv(_f):
        OPEN_WD.setdefault(_r["poi_key"], set()).add(int(_r["weekday"]))


def closed_weekdays(poi_key):
    """CSV 中缺 weekday 行 = 闭馆日（1=周一 ... 7=周日）。"""
    present = OPEN_WD.get(poi_key, set())
    return [w for w in range(1, 8) if w not in present]


def covers_weekend(poi_key):
    present = OPEN_WD.get(poi_key, set())
    return 6 in present and 7 in present


AMAP_SRC = "高德实测（phase3_amap_samples.json / demo_trip_input_snapshot.json，2026-12-08~11）"
OPEN_SRC = "官网/政府 portal（poi_open_period_v3.csv / poi_open_period_15点.csv，核实 2026-12-11）"


def cand(rank, poi_id, name, cat, lng, lat, dur, env, pmin, pmax, source,
         coord_note="高德实测坐标", verify_note="", tags=None):
    key = POI_KEY_BY_ID.get(poi_id)
    # B-4.6 补修：tags 显式传入优先；未传则按 tag_mapping.json 策略推导（poiTags→categoryTags）
    resolved_tags = list(tags) if tags else tags_for(poi_id, cat)
    return {
        "rank": rank,
        "poiKey": key,
        "amapPoiId": poi_id,
        "name": name,
        "city": "广州",
        "categoryRuleKey": cat,
        "tags": resolved_tags,
        "lng": lng,
        "lat": lat,
        "coordSource": coord_note,
        "durationMin": dur,
        "environment": env,
        "priceMin": pmin,
        "priceMax": pmax,
        "closedWeekdays": closed_weekdays(key) if key else None,
        "openCoversWeekend": covers_weekend(key) if key else False,
        "source": source,
        "verify": {
            "r11": "PASS",
            "r12": "PASS",
            "note": verify_note or "同城同类正式名；替换后 R1.1 相似度=1，R1.2 广州同城 PASS",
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
                 120, "INDOOR", None, None, AMAP_SRC + "；时段 " + OPEN_SRC),
            cand(2, "B0FFKIQ1AR", "广州艺术博物院", "museum_art", 113.326168, 23.101076,
                 120, "INDOOR", None, None, AMAP_SRC + "；时段 " + OPEN_SRC),
        ],
    },
    {
        "target": {"dayNo": 1, "orderNo": 2, "poiId": "B0IUPDSJHU", "poiName": "永庆坊",
                   "categoryRuleKey": "historic_street", "mustVisit": False, "fixedBooking": False},
        "eligibility": {"replaceable": True, "deletable": True, "note": "非必去非固定：四类动作均可用"},
        "candidates": [
            cand(1, "B00141SCP5", "荔枝湾", "historic_street", 113.235137, 23.119583,
                 90, "OUTDOOR", 0, 0, AMAP_SRC + "；时段 " + OPEN_SRC),
            cand(2, "B0IBSSLU04", "新河浦历史街区", "historic_street", 113.297486, 23.120275,
                 90, "OUTDOOR", 0, 0, AMAP_SRC + "；时段 " + OPEN_SRC),
        ],
    },
    {
        "target": {"dayNo": 1, "orderNo": 3, "poiId": "B0FFHOSSGH", "poiName": "沙面",
                   "categoryRuleKey": "historic_street", "mustVisit": False, "fixedBooking": False},
        "eligibility": {"replaceable": True, "deletable": True, "note": "非必去非固定：四类动作均可用"},
        "candidates": [
            cand(1, "B0IBSSLU04", "新河浦历史街区", "historic_street", 113.297486, 23.120275,
                 90, "OUTDOOR", 0, 0, AMAP_SRC + "；时段 " + OPEN_SRC),
            cand(2, "B00141SCP5", "荔枝湾", "historic_street", 113.235137, 23.119583,
                 90, "OUTDOOR", 0, 0, AMAP_SRC + "；时段 " + OPEN_SRC),
        ],
    },
    {
        "target": {"dayNo": 1, "orderNo": 4, "poiId": "B00140WBI1", "poiName": "广州塔",
                   "categoryRuleKey": "temple_tower", "mustVisit": True, "fixedBooking": True},
        "eligibility": {"replaceable": False, "deletable": False,
                        "note": "fixedBooking=true 固定预约：M5 自动修正不得替换/删除；下列候选仅作人工降级建议（需重新预约）"},
        "candidates": [
            cand(1, "B00140U00B", "六榕寺", "temple_tower", 113.260083, 23.127887,
                 45, "OUTDOOR", 0, 0, AMAP_SRC + "；时段 " + OPEN_SRC),
            cand(2, "B00140UHIZ", "石室圣心大教堂", "temple_tower", 113.251000, 23.118000,
                 60, "INDOOR", 0, 0, AMAP_SRC,
                 "演示估算坐标（见 violation_samples.json），非高德实测；仅人工降级建议，需人工重新预约",
                 "仅人工降级建议；坐标与开放时段以运行时 DB/CSV 为准，不得当作自动替换依据"),
        ],
    },
    {
        "target": {"dayNo": 2, "orderNo": 1, "poiId": "B00140U6L3", "poiName": "广东省博物馆",
                   "categoryRuleKey": "museum_art", "mustVisit": True, "fixedBooking": False},
        "eligibility": {"replaceable": True, "deletable": False, "note": "mustVisit：可替换、不可删除"},
        "candidates": [
            cand(1, "B001408FD2", "黄埔军校旧址", "museum_art", 113.424710, 23.086062,
                 120, "INDOOR", None, None, AMAP_SRC + "；时段 " + OPEN_SRC),
            cand(2, "B00140BDXJ", "广东美术馆", "museum_art", 113.307228, 23.107950,
                 120, "INDOOR", None, None, AMAP_SRC + "；时段 " + OPEN_SRC),
        ],
    },
    {
        "target": {"dayNo": 2, "orderNo": 2, "poiId": "B00140USZS", "poiName": "南越王博物院",
                   "categoryRuleKey": "museum_art", "mustVisit": False, "fixedBooking": False},
        "eligibility": {"replaceable": True, "deletable": True, "note": "非必去非固定：四类动作均可用"},
        "candidates": [
            cand(1, "B0FFKIQ1AR", "广州艺术博物院", "museum_art", 113.326168, 23.101076,
                 120, "INDOOR", None, None, AMAP_SRC + "；时段 " + OPEN_SRC),
            cand(2, "B001408FD2", "黄埔军校旧址", "museum_art", 113.424710, 23.086062,
                 120, "INDOOR", None, None, AMAP_SRC + "；时段 " + OPEN_SRC),
        ],
    },
    {
        "target": {"dayNo": 2, "orderNo": 3, "poiId": "B0014014AD", "poiName": "白云山",
                   "categoryRuleKey": "garden_park", "mustVisit": False, "fixedBooking": False},
        "eligibility": {"replaceable": True, "deletable": True, "note": "非必去非固定：四类动作均可用"},
        "candidates": [
            cand(1, "B00140UFB8", "流花湖公园", "garden_park", 113.251095, 23.137289,
                 90, "OUTDOOR", 0, 0, AMAP_SRC + "；时段 " + OPEN_SRC),
            cand(2, "B00140W60B", "海心沙", "garden_park", 113.325151, 23.111694,
                 90, "OUTDOOR", 0, 0, AMAP_SRC + "；时段 " + OPEN_SRC),
        ],
    },
]

# ---------------------------------------------------------------- 契约结构基础（P0-4）
SNAPSHOT = json.loads((D / "demo_trip_input_snapshot.json").read_text(encoding="utf-8"))
DEMO_ITEMS = SNAPSHOT["trip_input"]["items"]

TRIP = {
    "destinationCity": "广州",
    "startDate": "2026-12-12",
    "days": SNAPSHOT["trip_input"]["days"],
    "daySettings": [{"dayNo": 1, "dayStartTime": "09:00"}, {"dayNo": 2, "dayStartTime": "09:00"}],
    "origin": {"name": "广州南站", "lng": 113.269, "lat": 22.988},
    "transportMode": "TRANSIT",
}

# POI 注册表：替换时同步展开 amapPoiId / poiName / lng / lat
REG = {}
for _it in DEMO_ITEMS:
    REG[_it["amapPoiId"]] = {"poiName": _it["poiName"], "lng": _it["lng"], "lat": _it["lat"]}
for _t in CANDIDATES:
    for _c in _t["candidates"]:
        REG[_c["amapPoiId"]] = {"poiName": _c["name"], "lng": _c["lng"], "lat": _c["lat"]}
REG["UNVERIFIED_PLACEHOLDER"] = {"poiName": "未核实地标", "lng": None, "lat": None}


def make_items(overrides=None):
    """返回完整 TripItemInput 结构 7 项；overrides: (day,order) -> 部分字段补丁。"""
    out = [json.loads(json.dumps(x, ensure_ascii=False)) for x in DEMO_ITEMS]
    for (day, order), patch in (overrides or {}).items():
        for x in out:
            if x["dayNo"] == day and x["orderNo"] == order:
                p = dict(patch)
                if "poiId" in p:
                    pid = p.pop("poiId")
                    reg = REG.get(pid, {})
                    x["amapPoiId"] = pid
                    x["poiName"] = reg.get("poiName", pid)
                    x["lng"] = reg.get("lng")
                    x["lat"] = reg.get("lat")
                x.update(p)
    return out


def fd(rule, level, day=None, order=None, evidence=None, suggestion=None, duration_source=None):
    """构造契约 Finding。trip 级 day=None → itemRef=null；日级 order=0。"""
    return {
        "itemRef": ({"dayNo": day, "orderNo": order if order is not None else 0}
                    if day is not None else None),
        "ruleCode": rule,
        "ruleVersion": RULESET,
        "level": level,
        "evidence": evidence or {"source": "B-4.6 参考模型合成样本"},
        "suggestion": suggestion,
        "penalty": PENALTY.get(rule, 0) if level in COUNTED else 0,
        "capped": False,
        "durationSource": duration_source,
    }


def finalize(findings):
    """按评分口径预置展示字段 capped（同规则同日 >2 / trip 级 >1 为 true）。"""
    counts = {}
    out = []
    for f in findings:
        rule = f["ruleCode"]
        day = (f.get("itemRef") or {}).get("dayNo", 0)
        key = (rule, "TRIP") if rule in TRIP_RULES else (rule, day)
        counts[key] = counts.get(key, 0) + 1
        cap = 1 if rule in TRIP_RULES else 2
        f["capped"] = f["level"] in COUNTED and counts[key] > cap
        out.append(f)
    return out


def metrics(findings):
    fail = weighted = capped = 0
    counts = {}
    for f in findings:
        if f["level"] not in COUNTED:
            continue
        rule = f["ruleCode"]
        p = f.get("penalty", PENALTY.get(rule, 0))
        weighted += p
        if f["level"] == "FAIL":
            fail += 1
        day = (f.get("itemRef") or {}).get("dayNo", 0)
        key = (rule, "TRIP") if rule in TRIP_RULES else (rule, day)
        counts[key] = counts.get(key, 0) + 1
        cap = 1 if rule in TRIP_RULES else 2
        if counts[key] <= cap:
            capped += p
    score = max(0, min(100, round(100 - capped)))
    return {"failCount": fail, "weightedPenalty": weighted,
            "cappedPenalty": capped, "score": score}


def state_hash(items):
    ordered = sorted(items, key=lambda x: (x["dayNo"], x["orderNo"]))
    parts = [json.dumps({k: it.get(k) for k in STATE_HASH_KEYS},
                        ensure_ascii=False, separators=(",", ":")) for it in ordered]
    return hashlib.sha256(("[" + ",".join(parts) + "]").encode("utf-8")).hexdigest()


def better(before, after):
    ka = (before["failCount"], before["weightedPenalty"], -before["score"])
    kb = (after["failCount"], after["weightedPenalty"], -after["score"])
    return kb < ka


def replay(sample):
    """独立参考模型：产出 status/reason/iterations/finalScore/baseline/trace。"""
    cur_items = sample["baseline"]["items"]
    cur_fds = sample["baseline"]["findings"]
    cur = metrics(cur_fds)
    baseline = dict(cur)
    seen = {state_hash(cur_items)}
    status = reason = None
    iterations = 0
    trace = []

    for step in sample["iterations"]:
        iterations = step["iteration"]
        code = step["actionCode"]
        new_items = step["itemsAfter"]
        new_fds = step["findingsAfter"]
        new = metrics(new_fds)
        h = state_hash(new_items)

        row = {
            "iteration": iterations,
            "actionCode": code,
            "targetItem": step.get("targetItem"),
            "failCountBefore": cur["failCount"], "failCountAfter": new["failCount"],
            "weightedPenaltyBefore": cur["weightedPenalty"],
            "weightedPenaltyAfter": new["weightedPenalty"],
            "scoreBefore": cur["score"], "scoreAfter": new["score"],
            "accepted": False, "reason": "",
        }

        # P0-2：非 MVP 动作只生成建议，不进入执行/接受/回滚
        if code not in AUTO_ACTIONS:
            row["reason"] = "非 MVP 动作仅生成建议，不进入自动迭代"
            trace.append(row)
            continue
        if h in seen:
            status, reason = "NOT_CONVERGED", "REPEATED_STATE"
            row["reason"] = "重复 stateHash，回滚并停止"
            trace.append(row)
            break
        if not better(cur, new):
            row["reason"] = "字典序未严格改善，回滚"
            trace.append(row)
            continue

        cur_items, cur_fds, cur = new_items, new_fds, new
        seen.add(h)
        row["accepted"] = True
        row["reason"] = code
        trace.append(row)
        if cur["failCount"] == 0:
            status, reason = "CONVERGED", "failCount=0"
            break

    if status is None:
        if cur["failCount"] == 0:
            status, reason = "CONVERGED", "failCount=0"
        else:
            status, reason = "NOT_CONVERGED", "MAX_ITERATIONS"

    return {"status": status, "reason": reason, "iterations": iterations,
            "finalScore": cur["score"], "baseline": baseline, "trace": trace}


def ev_rr(rule, similarity=None, city=None, reason=None):
    if rule == "R1.1":
        return {"inputName": "未核实地标", "candidateName": "陈家祠",
                "similarity": 0.0 if similarity is None else similarity, "threshold": 0.6}
    if rule == "R1.2":
        return {"candidateCity": city or "广州", "tripCity": "广州"}
    return {"source": "B-4.6 参考模型合成样本", "reason": reason}


def sample(case_id, name, purpose, baseline_items, baseline_findings,
           iterations, want, baseline_capped=None):
    s = {
        "caseId": case_id,
        "name": name,
        "purpose": purpose,
        "trip": TRIP,
        "baseline": {"items": baseline_items, "findings": finalize(baseline_findings)},
        "iterations": [
            {
                "iteration": i["iteration"],
                "actionCode": i["actionCode"],
                "targetItem": i["targetItem"],
                "itemsAfter": i["itemsAfter"],
                "findingsAfter": finalize(i["findingsAfter"]),
            } for i in iterations
        ],
    }
    got = replay(s)
    # want 是独立写死的期望，生成器算出不一致即报错，避免静默写入错误样本
    for k, v in want.items():
        assert got[k] == v, (case_id, k, "expected", v, "actual", got[k])
    if baseline_capped is not None:
        assert got["baseline"]["cappedPenalty"] == baseline_capped, (
            case_id, "baseline cappedPenalty", baseline_capped, got["baseline"])
    exp = dict(want)
    exp["baseline"] = got["baseline"]
    exp["trace"] = got["trace"]
    s["expected"] = exp
    return s


UNKNOWN_ITEMS = {(1, 1): {"poiId": "UNVERIFIED_PLACEHOLDER"}}

SAMPLES = [
    sample(
        "REPAIR-01", "基线→替换→收敛（正例）",
        "T8/T10：基线 R1.1 FAIL 经 REPLACE_POI（MVP）一轮收敛，score 单调不降",
        make_items(UNKNOWN_ITEMS),
        [fd("R1.1", "FAIL", 1, 1, ev_rr("R1.1"))],
        [{"iteration": 1, "actionCode": "REPLACE_POI", "targetItem": {"dayNo": 1, "orderNo": 1},
          "itemsAfter": make_items({(1, 1): {"poiId": "B00140BDXJ"}}),
          "findingsAfter": [fd("R1.1", "PASS", 1, 1, ev_rr("R1.1", similarity=1.0))]}],
        {"status": "CONVERGED", "iterations": 1, "finalScore": 100},
    ),
    sample(
        "REPAIR-02", "字典序拒绝一轮→再修正→收敛（全 MVP）",
        "P0-2：第 1 轮 REPLACE_POI 增加 wp 被字典序拒绝；第 2/3 轮 MVP 动作修正并收敛；无 RESCHEDULE_BY_COMMUTE",
        make_items({**UNKNOWN_ITEMS, (1, 3): {"requestedStartTime": "10:00"}}),
        [fd("R1.1", "FAIL", 1, 1, ev_rr("R1.1")),
         fd("R2.2", "FAIL", 1, 3, {"requestedStartTime": "10:00", "earliestStartTime": "11:11"})],
        [
            {"iteration": 1, "actionCode": "REPLACE_POI", "targetItem": {"dayNo": 1, "orderNo": 2},
             "itemsAfter": make_items({**UNKNOWN_ITEMS, (1, 3): {"requestedStartTime": "10:00"},
                                       (1, 2): {"poiId": "B00141SCP5"}}),
             "findingsAfter": [fd("R1.1", "FAIL", 1, 1, ev_rr("R1.1")),
                               fd("R2.2", "FAIL", 1, 3, {"requestedStartTime": "10:00", "earliestStartTime": "11:11"}),
                               fd("R3.1", "WARN", 1, 2, {"reason": "候选环境不匹配"})]},
            {"iteration": 2, "actionCode": "REPLACE_POI", "targetItem": {"dayNo": 1, "orderNo": 1},
             "itemsAfter": make_items({(1, 1): {"poiId": "B00140BDXJ"},
                                       (1, 3): {"requestedStartTime": "10:00"}}),
             "findingsAfter": [fd("R1.1", "PASS", 1, 1, ev_rr("R1.1", similarity=1.0)),
                               fd("R2.2", "FAIL", 1, 3, {"requestedStartTime": "10:00", "earliestStartTime": "11:11"})]},
            {"iteration": 3, "actionCode": "MOVE_TO_OPEN", "targetItem": {"dayNo": 1, "orderNo": 3},
             "itemsAfter": make_items({(1, 1): {"poiId": "B00140BDXJ"},
                                       (1, 3): {"requestedStartTime": "11:30"}}),
             "findingsAfter": [fd("R1.1", "PASS", 1, 1, ev_rr("R1.1", similarity=1.0)),
                               fd("R2.2", "PASS", 1, 3, {"requestedStartTime": "11:30", "earliestStartTime": "11:11"})]},
        ],
        {"status": "CONVERGED", "iterations": 3, "finalScore": 100},
    ),
    sample(
        "REPAIR-03", "非 MVP 动作仅建议、不得收敛（P0-2 白名单反例）",
        "P0-2：RESCHEDULE_BY_COMMUTE 即使能让 findings 全 PASS，也只作建议（accepted=false），不得驱动收敛",
        make_items({**UNKNOWN_ITEMS, (1, 3): {"requestedStartTime": "10:00"}}),
        [fd("R1.1", "FAIL", 1, 1, ev_rr("R1.1")),
         fd("R2.2", "FAIL", 1, 3, {"requestedStartTime": "10:00", "earliestStartTime": "11:11"})],
        [{"iteration": 1, "actionCode": "RESCHEDULE_BY_COMMUTE", "targetItem": {"dayNo": 1, "orderNo": 3},
          "itemsAfter": make_items({(1, 1): {"poiId": "B00140BDXJ"},
                                    (1, 3): {"requestedStartTime": "11:30"}}),
          "findingsAfter": [fd("R1.1", "PASS", 1, 1, ev_rr("R1.1", similarity=1.0)),
                            fd("R2.2", "PASS", 1, 3, {"requestedStartTime": "11:30", "earliestStartTime": "11:11"})]}],
        {"status": "NOT_CONVERGED", "reason": "MAX_ITERATIONS", "iterations": 1, "finalScore": 70},
    ),
    sample(
        "R42-01", "R4.2 跨天按天封顶 + R4.1 trip 级只计 1 次",
        "P0-3：R4.2 按 (rule,day) 独立计数（每天 cap=2），R4.1 trip 级 cap=1；若误把 R4.2 当 trip 级会算成 capped=11",
        make_items(),
        [fd("R4.1", "FAIL", None, None, {"reason": "偏好未覆盖"}),
         fd("R4.2", "WARN", 1, 0, {"dayNo": 1, "budgetMin": 0, "budgetMax": 100}),
         fd("R4.2", "WARN", 1, 0, {"dayNo": 1, "budgetMin": 0, "budgetMax": 100}),
         fd("R4.2", "WARN", 1, 0, {"dayNo": 1, "budgetMin": 0, "budgetMax": 100}),
         fd("R4.2", "WARN", 2, 0, {"dayNo": 2, "budgetMin": 0, "budgetMax": 100}),
         fd("R4.2", "WARN", 2, 0, {"dayNo": 2, "budgetMin": 0, "budgetMax": 100})],
        [{"iteration": 1, "actionCode": "REPLACE_POI", "targetItem": {"dayNo": 1, "orderNo": 1},
          "itemsAfter": make_items({(1, 1): {"poiId": "B00140BDXJ"}}),
          "findingsAfter": [fd("R4.1", "PASS", None, None, {"reason": "偏好已覆盖"}),
                            fd("R4.2", "PASS", 1, 0, {"dayNo": 1}),
                            fd("R4.2", "PASS", 2, 0, {"dayNo": 2})]}],
        {"status": "CONVERGED", "iterations": 1, "finalScore": 100},
        baseline_capped=19,
    ),
    sample(
        "OSC-01", "stateHash 重复状态→回滚并停止",
        "护栏：动作产生历史出现过的 stateHash，立即回滚并 NOT_CONVERGED(REPEATED_STATE)",
        make_items({(1, 1): {"poiId": "B00140BDXJ"}}),
        [fd("R2.3", "FAIL", 1, 1, {"reason": "停留时长不足"}), fd("R3.1", "WARN", 1, 0, {"reason": "环境不匹配"})],
        [
            {"iteration": 1, "actionCode": "REPLACE_POI", "targetItem": {"dayNo": 1, "orderNo": 1},
             "itemsAfter": make_items({(1, 1): {"poiId": "B0FFKIQ1AR"}}),
             "findingsAfter": [fd("R2.3", "FAIL", 1, 1, {"reason": "停留时长不足"})]},
            {"iteration": 2, "actionCode": "REPLACE_POI", "targetItem": {"dayNo": 1, "orderNo": 1},
             "itemsAfter": make_items({(1, 1): {"poiId": "B00140BDXJ"}}),
             "findingsAfter": [fd("R2.3", "FAIL", 1, 1, {"reason": "停留时长不足"}),
                               fd("R3.1", "WARN", 1, 0, {"reason": "环境不匹配"})]},
        ],
        {"status": "NOT_CONVERGED", "reason": "REPEATED_STATE", "iterations": 2},
    ),
    sample(
        "OSC-02", "超过 3 轮→not_converged",
        "护栏：每轮字典序可接受但 fail 未清零，第 3 轮后仍有 fail → NOT_CONVERGED(MAX_ITERATIONS)",
        make_items(),
        [fd("R1.1", "FAIL", 1, 1, ev_rr("R1.1")),
         fd("R2.2", "FAIL", 1, 3, {"requestedStartTime": "10:00", "earliestStartTime": "11:11"}),
         fd("R2.3", "FAIL", 2, 1, {"reason": "停留时长不足"}),
         fd("R2.4", "FAIL", 2, 0, {"reason": "必去项被删"})],
        [
            {"iteration": 1, "actionCode": "REPLACE_POI", "targetItem": {"dayNo": 1, "orderNo": 1},
             "itemsAfter": make_items({(1, 1): {"poiId": "B00140BDXJ"}}),
             "findingsAfter": [fd("R2.2", "FAIL", 1, 3, {"requestedStartTime": "10:00", "earliestStartTime": "11:11"}),
                               fd("R2.3", "FAIL", 2, 1, {"reason": "停留时长不足"}),
                               fd("R2.4", "FAIL", 2, 0, {"reason": "必去项被删"})]},
            {"iteration": 2, "actionCode": "MOVE_TO_OPEN", "targetItem": {"dayNo": 1, "orderNo": 3},
             "itemsAfter": make_items({(1, 1): {"poiId": "B00140BDXJ"}, (1, 3): {"requestedStartTime": "11:30"}}),
             "findingsAfter": [fd("R2.3", "FAIL", 2, 1, {"reason": "停留时长不足"}),
                               fd("R2.4", "FAIL", 2, 0, {"reason": "必去项被删"})]},
            {"iteration": 3, "actionCode": "REPLACE_POI", "targetItem": {"dayNo": 2, "orderNo": 1},
             "itemsAfter": make_items({(1, 1): {"poiId": "B00140BDXJ"}, (1, 3): {"requestedStartTime": "11:30"},
                                       (2, 1): {"poiId": "B00140BDXJ"}}),
             "findingsAfter": [fd("R2.4", "FAIL", 2, 0, {"reason": "必去项被删"})]},
        ],
        {"status": "NOT_CONVERGED", "reason": "MAX_ITERATIONS", "iterations": 3},
    ),
]


def write_json(name, obj):
    (D / name).write_text(json.dumps(obj, ensure_ascii=False, indent=2) + "\n",
                          encoding="utf-8", newline="\n")


def main():
    assert len(CANDIDATES) == 7
    for t in CANDIDATES:
        tg = t["target"]
        assert len(t["candidates"]) == 2, tg
        for c in t["candidates"]:
            assert c["amapPoiId"] != tg["poiId"], c
            assert c["amapPoiId"] not in DEMO_IDS, c
            assert c["categoryRuleKey"] == tg["categoryRuleKey"], c
            assert c["lng"] and c["lat"], c
            assert c["poiKey"] in OPEN_WD, ("候选缺开放时段数据", c["poiKey"])
            # B-4.6 补修：tags 必须是字符串数组，且与 tag_mapping 策略一致；非 fixed 候选非空
            assert isinstance(c["tags"], list) and all(isinstance(x, str) for x in c["tags"]), c
            assert c["tags"] == tags_for(c["amapPoiId"], c["categoryRuleKey"]), (c, c["tags"])
            if t["eligibility"].get("replaceable", False):
                assert c["tags"], ("自动可替换候选 tags 不可为空", c["name"])
    all_cand = [c["amapPoiId"] for t in CANDIDATES for c in t["candidates"]]

    write_json("replacement_candidates.json", {
        "_meta": {
            "purpose": "B-4.6 阶段四：每个演示 POI 备 2 个真实高德替换候选（供 A 的 RepairPlanner / D 的 repair 流程消费）",
            "built_by": "B（陈俊铭）", "built_at": CHECKED, "ruleset_version": RULESET,
            "schema": "target{dayNo,orderNo,poiId,poiName,categoryRuleKey,mustVisit,fixedBooking} + "
                      "eligibility{replaceable,deletable,note} + candidates[2]{rank,poiKey,amapPoiId,name,city,"
                      "categoryRuleKey,tags,lng,lat,coordSource,durationMin,environment,priceMin,priceMax,"
                      "closedWeekdays,openCoversWeekend,source,verify}",
            "tagsPolicy": "tags 为字符串数组；来源同 data/tag_mapping.json：poiTags 非空取 poiTags，"
                          "否则按 categoryRuleKey 取 categoryTags，皆空为 []；"
                          "museum_art→[博物馆]、historic_street→[历史街区]、garden_park→[自然风光]、"
                          "temple_tower→[历史建筑,宗教]；石室圣心 B00140UHIZ 由 poiTags 命中同值。",
            "constraints": [
                "tags 必须为字符串数组；自动可替换候选（非 fixedBooking）tags 必须非空",
                "候选均为真实高德 POI，坐标/id 取自仓库已核实数据；同类同城，替换后 R1.1/R1.2 预期 PASS",
                "候选不在演示行程 7 项内；候选池可被多个目标复用（同一真实 POI 可作多处替换）",
                "mustVisit：可替换、不可删除；fixedBooking：自动修正不得替换/删除，候选仅人工降级建议",
                "poiKey 与 poi_knowledge_25条.csv / poi_open_period_v3.csv 对齐（PR#39 V7 种子同源）",
                "closedWeekdays 由本地 CSV 的 weekday 缺失行自动推导；黄埔军校=周一闭馆（CSV 无 weekday=1 行）",
                "石室圣心 coordSource 标注为演示估算，仅用于人工降级建议，不进自动替换计算",
            ],
            "total": {"targets": len(CANDIDATES), "candidates": len(all_cand)},
        },
        "targets": CANDIDATES,
    })

    write_json("repair_samples.json", {
        "_meta": {
            "purpose": "B-4.6 阶段四：契约结构修正闭环回测样本 + 30-50 条标注样本混淆矩阵输入",
            "built_by": "B（陈俊铭）", "built_at": CHECKED, "ruleset_version": RULESET,
            "plan_version": "编码实施计划 V1.3 附录 D 4.6",
            "baseline_source": "demo_trip_input_snapshot.json（完整 7 项契约结构）；findings 由 B-2.6 违规样本口径构造",
            "schema": "样本 {caseId,name,purpose,trip(days/origin),baseline{items,findings},iterations[],expected}",
            "penaltyTable": PENALTY, "tripRules": TRIP_RULES,
            "dayRules": ["R4.2", "R2.4"],
            "maxIterations": MAX_ITERATIONS, "actionPriority": ACTION_PRIORITY,
            "autoExecutableActions": AUTO_ACTIONS,
            "rules": {
                "cappedPenalty": "同规则同日≤2；trip 级规则（仅 R4.1）≤1；R4.2 按 (rule,day) 计；WARN/FAIL 才扣",
                "score": "round(clamp(100 - ΣcappedPenalty, 0, 100))",
                "weightedPenalty": "Σ WARN/FAIL 的 penalty（不封顶），仅供字典序，不参与评分",
                "accept": "字典序 (failCount, weightedPenalty, -score) 严格变小才接受，否则回滚",
                "nonMvpActions": "非 autoExecutableActions 的动作仅生成建议（accepted=false），不进入迭代/评分",
                "stateHashKeys": STATE_HASH_KEYS,
                "stateHash": "sha256(规范 JSON：items 按 dayNo/orderNo 排序，键序见 stateHashKeys，无空格/UTF-8)；"
                             "命中历史即回滚停止。规范待 A 的 ConvergenceGuard 合入后核对，如不一致按 A 为准重算。",
                "status": "failCount=0 → CONVERGED；stateHash 重复 → NOT_CONVERGED(REPEATED_STATE)；"
                          "轮数>3 仍 fail → NOT_CONVERGED(MAX_ITERATIONS)",
            },
            "labeledSamples": {
                "file": "data/labeled_samples.json",
                "count": 36,
                "role": "B-3.2 已标注 R1.1/R1.2/R2.1/R2.2 样本，由 phase4_backtest.py 显式消费，"
                        "与 6 条修正样本合计 42 条（30-50 区间），产出混淆矩阵草稿",
            },
            "note": "样本可在 A/D 侧转换为 TripItemsUpdateReq/RepairSubmitReq 直接对拍；"
                    "由 phase4_backtest.py 与 B46ReplayTest 以同一参考模型 replay 并断言 expected（含逐轮 trace）。",
        },
        "samples": SAMPLES,
    })
    print("B-4.6 data generated (PR#37 返修版): replacement_candidates.json, repair_samples.json")
    print(f"  targets={len(CANDIDATES)} candidates={len(all_cand)} repair_samples={len(SAMPLES)}")


if __name__ == "__main__":
    main()
