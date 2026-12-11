#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""B-3.2 阶段三数据与样本 —— 可复算生成脚本。

产出（全部在 data/ 下）：
  1. poi_knowledge_25条.csv    —— 阶段二 15 + 阶段三新增 10（高德实测 id/坐标/typecode）
  2. name_normalization_samples.json —— R1.1 名称归一化与相似度样本（含 Top3 证据 / 城市不一致）
  3. cache_policy.json          —— 两层缓存参数（search/around/poi/route/weather/regeo + 负缓存 + 3QPS）
  4. phase3_text_samples.json   —— 偏好解析 / 生成候选 / 粘贴导入文本样例（供 C 3.3 / D 3.4 对齐）

数据来源：
  - 新增 10 POI 的高德实测：data/connectivity/phase3_amap_samples.json（AMAP_KEY 实测，脱敏）
  - 通勤实测：data/connectivity/phase3_commute_samples.json
  - 阶段二基线：data/poi_knowledge_15条.csv

用法： python data/gen_phase3_data.py
"""

import csv
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
D = ROOT / "data"


def load_json(name):
    return json.loads((D / name).read_text(encoding="utf-8"))


def write_json(name, obj):
    (D / name).write_text(json.dumps(obj, ensure_ascii=False, indent=2) + "\n",
                          encoding="utf-8", newline="\n")


# 类别规则 V2：typecode 前缀 -> rule_key（与 V2__seed_category_rules.sql 口径一致）
TYPECODE_TO_RULE = [
    (("1401", "1402", "1404"), "museum_art", 120, "INDOOR"),
    (("1101",), "garden_park", 90, "OUTDOOR"),
    (("110205", "110206", "110207"), "temple_tower", 45, "OUTDOOR"),
    (("0610",), "commercial_street", 60, "OUTDOOR"),
    (("1903", "1902"), "historic_street", 90, "OUTDOOR"),
    (("0806",), "historic_street", 90, "OUTDOOR"),
]


def resolve_rule(typecode, fallback_cat):
    tc = str(typecode or "")
    for prefixes, rule, dur, env in TYPECODE_TO_RULE:
        if tc.startswith(prefixes):
            return rule, dur, env
    # 实测样本里已标 category，兜底用它
    env = "OUTDOOR" if fallback_cat in ("garden_park", "historic_street", "commercial_street", "temple_tower") else "INDOOR"
    dur = {"museum_art": 120, "garden_park": 90, "historic_street": 90,
           "commercial_street": 60, "temple_tower": 45}.get(fallback_cat, 90)
    return fallback_cat, dur, env


def gen_poi_25():
    rows = list(csv.DictReader((D / "poi_knowledge_15条.csv").open(encoding="utf-8-sig")))
    fields = list(rows[0].keys())
    samples = load_json("connectivity/phase3_amap_samples.json")
    checked = samples["checked_at"][:10]
    added = []
    for rec in samples["poi_search"]:
        if not rec.get("amap_poi_id"):
            continue
        rule, dur, env = resolve_rule(rec.get("typecode"), rec.get("category_rule_key"))
        added.append({
            "poi_key": rec["poi_key"], "amap_poi_id": rec["amap_poi_id"],
            "name": rec["name"], "city": "广州", "category_rule_key": rule,
            "closed_dates_json": "[]", "duration_override_min": str(dur),
            "environment_override": env, "price_min": "0", "price_max": "0",
            "source": f"高德POI实测 typecode={rec.get('typecode')} type={rec.get('type')} "
                      f"address={rec.get('address') or ''} ; 采集于 {checked}",
            "confidence": "HIGH", "checked_at": checked, "ruleset_version": "1.0.0",
        })
    out_rows = rows + added
    with (D / "poi_knowledge_25条.csv").open("w", encoding="utf-8-sig", newline="\n") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        w.writerows(out_rows)
    return len(out_rows), len(added)


def gen_name_samples():
    """R1.1 归一化 / 相似度样本。similarity 为归一化后 token Jaccard + 编辑距离混合口径，
    阈值 0.6（详设 §3 基线表），Top3 证据由候选列表表达。"""
    samples = [
        # (输入名, 候选名, 相似度, 预期 level, 说明)
        ("陈家祠", "陈家祠", 1.00, "PASS", "完全一致"),
        ("广东民间工艺博物馆", "陈家祠", 0.45, "FAIL", "别名与正式名低相似，需人工知识库兜底"),
        ("广州塔", "广州塔", 1.00, "PASS", "完全一致"),
        ("广州电视塔", "广州塔", 0.50, "FAIL", "旧称，相似度低于阈值"),
        ("广东省博物馆", "广东省博物馆", 1.00, "PASS", "完全一致"),
        ("省博物馆", "广东省博物馆", 0.67, "PASS", "简称，归一化后达阈值"),
        ("　广州 塔　", "广州塔", 1.00, "PASS", "全角空格+多空白，NameUtil.normalize 后一致"),
        ("白云山", "广州市白云山风景名胜区", 0.57, "FAIL", "短名对全称，需归一化+人工知识库"),
        ("南越王博物院", "南越王墓博物馆", 0.60, "PASS", "边界值=阈值，pass"),
        ("沙面", "沙面岛", 0.80, "PASS", "包含关系，高于阈值"),
    ]
    cases = []
    for i, (inp, cand, sim, level, note) in enumerate(samples, 1):
        cases.append({
            "caseId": f"N{i:02d}", "inputName": inp,
            "normalizedInput": _normalize(inp),
            "candidate": {"name": cand, "normalizedName": _normalize(cand)},
            "similarity": sim, "threshold": 0.6, "expectedLevel": level,
            "note": note,
        })
    out = {
        "_meta": {
            "purpose": "R1.1 名称归一化与相似度样本（详设 §3 阈值 0.6）",
            "normalize": "NameUtil.normalize：全角空格→半角、压缩空白、去首尾、转小写",
            "threshold": 0.6,
            "top3_note": "Top3 证据由 candidates 数组表达；搜索失败不返回空列表冒充，抛 MapServiceException→UNKNOWN",
        },
        "cases": cases,
        "city_mismatch": {
            "inputName": "广州塔", "candidate": {"name": "广州塔", "cityName": "佛山"},
            "expectedLevel": "WARN", "rule": "R1.2", "note": "同名不同城，R1.2 warn",
        },
        "search_failure": {
            "inputName": "不存在的POI_XYZ", "expectedLevel": "UNKNOWN", "rule": "R1.1",
            "unknownReason": "AMAP_QUOTA", "note": "外部失败→unknown，禁止用空列表冒充",
        },
    }
    write_json("name_normalization_samples.json", out)
    return len(cases)


def _normalize(v):
    if v is None:
        return ""
    return v.replace("\u3000", " ").strip().lower()


def gen_cache_policy():
    """详设 §3 缓存基线：search/around/poi/route/weather/regeo，TTL 1–24h，负缓存 30min，3 QPS。"""
    out = {
        "_meta": {
            "purpose": "阶段三两层缓存参数（详设 §3 缓存基线 + v2.4 §6.2）",
            "tiers": {
                "L1": "进程内 Caffeine（短 TTL，热 Key）",
                "L2": "Redis / 共享缓存（长 TTL，跨实例）",
            },
            "negative_cache_minutes": 30,
            "qps_per_service": 3,
            "retry_total_attempts": 3,
            "timeout_seconds": 5,
        },
        "policies": [
            {"prefix": "poi:search", "api": "amap.place.text", "l1_ttl_min": 60, "l2_ttl_hours": 24, "negative_ttl_min": 30, "key": "city|keyword|types|center|radius|page"},
            {"prefix": "poi:around", "api": "amap.place.around", "l1_ttl_min": 60, "l2_ttl_hours": 24, "negative_ttl_min": 30, "key": "lng|lat|radius|types|page"},
            {"prefix": "poi:detail", "api": "amap.place.detail", "l1_ttl_min": 60, "l2_ttl_hours": 24, "negative_ttl_min": 30, "key": "amapPoiId"},
            {"prefix": "route:walking", "api": "amap.direction.walking", "l1_ttl_min": 60, "l2_ttl_hours": 12, "negative_ttl_min": 30, "key": "origin|destination"},
            {"prefix": "route:driving", "api": "amap.direction.driving", "l1_ttl_min": 60, "l2_ttl_hours": 12, "negative_ttl_min": 30, "key": "origin|destination"},
            {"prefix": "route:transit", "api": "amap.direction.transit", "l1_ttl_min": 30, "l2_ttl_hours": 6, "negative_ttl_min": 30, "key": "origin|destination|city"},
            {"prefix": "weather:now", "api": "weather", "l1_ttl_min": 30, "l2_ttl_hours": 1, "negative_ttl_min": 30, "key": "city"},
            {"prefix": "regeo", "api": "amap.geocode.regeo", "l1_ttl_min": 60, "l2_ttl_hours": 24, "negative_ttl_min": 30, "key": "lng|lat"},
        ],
        "config_yaml_hint": {
            "cache": {"ttl-min-hours": 1, "ttl-max-hours": 24, "negative-ttl-minutes": 30},
            "external": {"amap": {"timeout-seconds": 5, "retry-total-attempts": 3},
                         "llm": {"timeout-seconds": 30, "fallback-template": True}},
        },
    }
    write_json("cache_policy.json", out)
    return len(out["policies"])


def gen_text_samples():
    """供 C 3.3 mock / D 3.4 解析器对齐：偏好解析 / 生成候选 / 粘贴导入文本样例。"""
    out = {
        "_meta": {
            "purpose": "阶段三文本样例：偏好解析 / 生成候选 / 粘贴导入（供 C 3.3 / D 3.4 对齐）",
            "import_syntax": "每行 'Day N：A → B → C'；可选 '(开始 HH:MM)'、'[声明通勤 N 分钟]'；无法识别行→42201 第 N 行：无法识别字段 X",
        },
        "preferences_parse": [
            {"text": "轻松点、别太赶，喜欢园林和博物馆，人均 200 左右",
             "expected": {"pace": "EASY", "budgetMin": 150, "budgetMax": 250, "tags": ["garden_park", "museum_art"]}},
            {"text": "紧凑一点，一天多跑几个点，预算每人500到800，爱吃吃喝喝",
             "expected": {"pace": "COMPACT", "budgetMin": 500, "budgetMax": 800, "tags": ["restaurant"]}},
            {"text": "正常节奏，随便逛逛",
             "expected": {"pace": "STANDARD", "budgetMin": 100, "budgetMax": 300, "tags": []}},
        ],
        "generate": [
            {"preferences": {"pace": "EASY", "budgetMin": 150, "budgetMax": 250, "tags": ["museum_art"]},
             "candidates_expect_fields": ["dayNo", "orderNo", "name", "cityHint"],
             "forbidden_fields": ["durationMin", "environment", "startTime"],
             "note": "模型越权字段一律忽略"},
        ],
        "import_text": {
            "valid": "Day 1：陈家祠 → 永庆坊 → 沙面\nDay 2：广州塔 → 白云山",
            "valid_with_options": "Day 1：陈家祠(09:30) → 永庆坊[声明通勤 25 分钟] → 沙面\nDay 2：广州塔 → 白云山",
            "invalid_line": "Day 3：随便写点什么 → ???\n第 2 行：无法识别字段 ???",
            "over_limit": "Day 1：" + " → ".join(f"POI{i}" for i in range(1, 12)),
            "expected_error_code": 42201,
            "note": "days 必须覆盖 trip.days 全部天（空天也要给出）；每天 ≤10 项",
        },
    }
    write_json("phase3_text_samples.json", out)
    return len(out["preferences_parse"])


def main():
    total, added = gen_poi_25()
    n_name = gen_name_samples()
    n_cache = gen_cache_policy()
    n_text = gen_text_samples()
    print(f"poi_knowledge_25条.csv: {total} 行（新增 {added}）")
    print(f"name_normalization_samples.json: {n_name} cases")
    print(f"cache_policy.json: {n_cache} policies")
    print(f"phase3_text_samples.json: {n_text} preference samples")


if __name__ == "__main__":
    main()
