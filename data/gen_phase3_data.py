#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""B-3.2 阶段三数据与样本 —— 可复算生成脚本（PR#23 复审整改版）。

产出（全部在 data/ 下）：
  1. poi_knowledge_25条.csv            —— 阶段二 15 + 新增 10（价格未核实留空）
  2. poi_open_period_v3.csv            —— 新增 10 POI 周时段（闭馆日不写行）
  3. name_normalization_samples.json   —— Jaro-Winkler 归一化样本 + Top3 证据
  4. labeled_samples.json              —— R1.1/R1.2/R2.1/R2.2 标注样本（36 条）
  5. cache_policy.json                 —— 六个规范前缀 / 8 条策略（组长附件统一版）
  6. phase3_text_samples.json          —— 偏好解析 / 生成候选 / 粘贴导入文本样例

数据来源：
  - 新增 10 POI 高德实测：data/connectivity/phase3_amap_samples.json（AMAP_KEY 实测，脱敏）
  - 通勤实测：data/connectivity/phase3_commute_samples.json
  - 阶段二基线：data/poi_knowledge_15条.csv
  - 开放时段：各 POI 官网 / 政府门户 / 公开景点资料，核实日期 2026-12-11

用法： python data/gen_phase3_data.py
"""

import csv
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
D = ROOT / "data"
CHECKED = "2026-12-11"


def load_json(name):
    return json.loads((D / name).read_text(encoding="utf-8"))


def write_json(name, obj):
    (D / name).write_text(
        json.dumps(obj, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8", newline="\n",
    )


def write_csv(name, fields, rows):
    with (D / name).open("w", encoding="utf-8-sig", newline="\n") as f:
        w = csv.DictWriter(f, fieldnames=fields, lineterminator="\n")
        w.writeheader()
        w.writerows(rows)


# ---------------------------------------------------------------- POI 主数据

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
    env = "OUTDOOR" if fallback_cat in (
        "garden_park", "historic_street", "commercial_street", "temple_tower"
    ) else "INDOOR"
    dur = {
        "museum_art": 120, "garden_park": 90, "historic_street": 90,
        "commercial_street": 60, "temple_tower": 45,
    }.get(fallback_cat, 90)
    return fallback_cat, dur, env


# 未核实价格一律留空（CSV 空串 → DB null）；0/0 仅用于已核实免费。
PRICE_INFO = {
    "gd_art_museum": ("", "", "价格未核实留空（DB null）"),
    "yuyin_shanfang": ("18", "18", "价格：余荫山房官网游览须知 全票18元 核于2026-12-11"),
    "liurong_temple": ("0", "0", "价格：广州市越秀区政府参观指引 门票免费 核于2026-12-11"),
    "shangxiajiu": ("0", "0", "价格：上下九步行街景点资料 门票免费全天开放 核于2026-12-11"),
    "lizhiwan": ("0", "0", "价格：荔枝湾涌景点资料 免费入场 核于2026-12-11"),
    "huangpu_military": ("", "", "价格未核实留空（DB null）"),
    "liuhua_park": ("0", "0", "价格：广州文旅/南方+ 公园免费 核于2026-12-11"),
    "haixinsha": ("0", "0", "价格：海心沙亚运公园景点资料 免费入场 核于2026-12-11"),
    "gz_art_museum": ("", "", "价格未核实留空（DB null）"),
    "xinhepuj": ("0", "0", "价格：新河浦历史街区景点资料 免费入场 核于2026-12-11"),
}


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
        pmin, pmax, price_note = PRICE_INFO[rec["poi_key"]]
        added.append({
            "poi_key": rec["poi_key"], "amap_poi_id": rec["amap_poi_id"],
            "name": rec["name"], "city": "广州", "category_rule_key": rule,
            "closed_dates_json": "[]", "duration_override_min": str(dur),
            "environment_override": env, "price_min": pmin, "price_max": pmax,
            "source": f"高德POI实测 typecode={rec.get('typecode')} type={rec.get('type')} "
                      f"address={rec.get('address') or ''} ; 采集于 {checked} ; {price_note}",
            "confidence": "HIGH", "checked_at": checked, "ruleset_version": "1.0.0",
        })
    out_rows = rows + added
    write_csv("poi_knowledge_25条.csv", fields, out_rows)
    return len(out_rows), len(added)


# ---------------------------------------------------------------- 开放时段 v3
# weekday: 1=周一 ... 7=周日；闭馆日不写行，禁止用空行/[] 表示“无闭馆”。

OPEN_PERIOD_V3 = {
    "gd_art_museum": ([2, 3, 4, 5, 6, 7], "09:00", "17:00", "16:30",
                      "广东美术馆官网参观指南：周二至周日9:00-17:00(16:30停止入场)，周一闭馆"),
    "yuyin_shanfang": ([1, 2, 3, 4, 5, 6, 7], "08:00", "18:00", "17:00",
                       "余荫山房官网游览须知：8:00-18:00全年，17:00停止售票入园"),
    "liurong_temple": ([1, 2, 3, 4, 5, 6, 7], "08:00", "16:30", "16:00",
                       "广州市越秀区政府参观指引：8:00-16:30；2026越秀发布：16:00停止入园"),
    "shangxiajiu": ([1, 2, 3, 4, 5, 6, 7], "00:00", "23:59", "",
                    "上下九步行街景点资料：全天开放、免费"),
    "lizhiwan": ([1, 2, 3, 4, 5, 6, 7], "00:00", "23:59", "",
                 "荔枝湾涌景点资料：全年全天开放；大戏台演出另计"),
    "huangpu_military": ([2, 3, 4, 5, 6, 7], "09:00", "17:00", "16:30",
                         "黄埔军校旧址纪念馆官网：周二至周日9:00-17:00(16:30停止入馆)，周一闭馆"),
    "liuhua_park": ([1, 2, 3, 4, 5, 6, 7], "06:00", "22:00", "",
                    "广州文旅/南方+：流花湖公园每日6:00-22:00，免费"),
    "haixinsha": ([1, 2, 3, 4, 5, 6, 7], "07:00", "23:00", "",
                  "海心沙亚运公园景点资料：07:00-23:00，免费入场"),
    "gz_art_museum": ([2, 3, 4, 5, 6, 7], "09:00", "17:30", "17:00",
                      "广州艺术博物院官网：周二至周日9:00-17:30(17:00停止入场)，周一闭馆"),
    "xinhepuj": ([1, 2, 3, 4, 5, 6, 7], "00:00", "23:59", "",
                 "新河浦历史文化街区景点资料：24小时全年无休、免费"),
}


def gen_open_period_v3():
    fields = ["poi_key", "weekday", "open_time", "close_time", "last_entry_time",
              "valid_from", "valid_to", "source", "updated_at"]
    rows = []
    for key, (days, op, cl, last, source) in OPEN_PERIOD_V3.items():
        for wd in days:
            rows.append({
                "poi_key": key, "weekday": wd, "open_time": op, "close_time": cl,
                "last_entry_time": last, "valid_from": "", "valid_to": "",
                "source": source, "updated_at": CHECKED,
            })
    write_csv("poi_open_period_v3.csv", fields, rows)
    return len(rows)


# ---------------------------------------------------------------- 名称归一化

def normalize(value):
    """与 main 的 NameUtil.normalize 对齐：全角空格→半角、压缩空白、去首尾、小写。"""
    if value is None:
        return ""
    return re.sub(r"\s+", " ", value.replace("\u3000", " ").strip()).lower()


def jaro_winkler(s1, s2):
    """字符级 Jaro-Winkler。

    组长复算口径：match window = max(len)//2 - 1；prefix≤4；prefix scaling 0.1；
    boost threshold = 0（Jaro 值也加前缀提升）。已用 N04/N08/N09 对齐验证。
    """
    s1, s2 = normalize(s1), normalize(s2)
    if s1 == s2:
        return 1.0
    l1, l2 = len(s1), len(s2)
    if l1 == 0 or l2 == 0:
        return 0.0
    window = max(max(l1, l2) // 2 - 1, 0)
    m1 = [False] * l1
    m2 = [False] * l2
    matches = 0
    for i, ch in enumerate(s1):
        for j in range(max(0, i - window), min(i + window + 1, l2)):
            if not m2[j] and ch == s2[j]:
                m1[i] = m2[j] = True
                matches += 1
                break
    if matches == 0:
        return 0.0
    k = transpositions = 0
    for i in range(l1):
        if m1[i]:
            while not m2[k]:
                k += 1
            if s1[i] != s2[k]:
                transpositions += 1
            k += 1
    transpositions //= 2
    jaro = (matches / l1 + matches / l2 + (matches - transpositions) / matches) / 3
    prefix = 0
    for a, b in zip(s1, s2):
        if a != b or prefix == 4:
            break
        prefix += 1
    return jaro + prefix * 0.1 * (1 - jaro)


# (caseId, 输入名, 候选名, 候选 amapPoiId, 候选 cityName, 说明, 是否边界)
NAME_CASES = [
    ("N01", "陈家祠", "陈家祠", "B00140B59N", "广州", "完全一致", False),
    ("N02", "广东民间工艺博物馆", "陈家祠", "B00140B59N", "广州", "别名与正式名低相似，需人工知识库兜底", False),
    ("N03", "广州塔", "广州塔", "B00140WBI1", "广州", "完全一致", False),
    ("N04", "广州电视塔", "广州塔", "B00140WBI1", "广州", "旧称，按 JW 应为 PASS（组长复算 0.751）", False),
    ("N05", "广东省博物馆", "广东省博物馆", "B00140U6L3", "广州", "完全一致", False),
    ("N06", "省博物馆", "广东省博物馆", "B00140U6L3", "广州", "简称，JW 高于阈值", False),
    ("N07", "　广州 塔　", "广州塔", "B00140WBI1", "广州", "全角空格+多空白，normalize 后一致", False),
    ("N08", "白云山", "广州市白云山风景名胜区", "B0014014AD", "广州", "短名对全称，JW 应为 PASS（组长复算 0.758）", False),
    ("N09", "南越王博物院", "南越王墓博物馆", "B00140USZS", "广州", "非阈值边界，JW 应为 PASS（组长复算 0.894）", False),
    ("N10", "沙面", "沙面岛", "B0FFHOSSGH", "广州", "包含关系，高于阈值", False),
    ("N11", "荔湾", "荔枝湾", "B00141SCP5", "广州", "真实边界样本： district 简称 vs POI，JW≈0.650", True),
    ("N12", "白山", "白云山", "B0014014AD", "广州", "真实边界样本：短名，JW≈0.650", True),
    ("N13", "光孝寺", "六榕寺", "B00140U00B", "广州", "真实边界样本：同城两类寺庙，JW≈0.556 → FAIL", True),
    ("N14", "广东美术馆", "广州艺术博物院", "B0FFKIQ1AR", "广州", "真实边界样本：同城两类美术馆，JW≈0.606 → PASS", True),
]


def gen_name_samples():
    cases = []
    for cid, inp, cand, poi_id, city, note, boundary in NAME_CASES:
        sim = round(jaro_winkler(inp, cand), 3)
        level = "PASS" if sim >= 0.6 else "FAIL"
        cases.append({
            "caseId": cid, "inputName": inp, "normalizedInput": normalize(inp),
            "candidate": {
                "name": cand, "normalizedName": normalize(cand),
                "amapPoiId": poi_id, "cityName": city,
            },
            "similarity": sim, "threshold": 0.6, "expectedLevel": level,
            "boundary": boundary, "note": note,
        })

    # N04/N08/N09 必须与组长复算一致，防止口径再次漂移。
    by_id = {c["caseId"]: c for c in cases}
    assert by_id["N04"]["similarity"] == 0.751
    assert by_id["N08"]["similarity"] == 0.758
    assert by_id["N09"]["similarity"] == 0.894
    assert sum(1 for c in cases if c["boundary"]) >= 3

    top3_pool = [
        ("广州塔", "B00140WBI1", "广州"),
        ("广州博物馆(镇海楼展区)", "B00140T14E", "广州"),
        ("广州艺术博物院", "B0FFKIQ1AR", "广州"),
    ]
    top3 = sorted(
        [{
            "name": n, "amapPoiId": pid, "cityName": city,
            "similarity": round(jaro_winkler("广州电视塔", n), 3),
        } for n, pid, city in top3_pool],
        key=lambda x: -x["similarity"],
    )

    out = {
        "_meta": {
            "purpose": "R1.1 名称归一化与相似度样本（PR#23 复审整改：Jaro-Winkler 口径）",
            "normalize": "NameUtil.normalize：全角空格→半角、压缩空白、去首尾、转小写",
            "algorithm": "Jaro-Winkler（字符级；match window=max(len)//2-1；prefix≤4；prefix scaling=0.1；boost threshold=0）",
            "threshold": 0.6,
            "calibration_check": "N04=0.751 / N08=0.758 / N09=0.894，与组长复算一致",
            "top3_note": "cases[].candidate 给出候选 amapPoiId / cityName；top3_evidence 给出 3 候选证据；搜索失败→UNKNOWN，禁止空列表冒充",
        },
        "cases": cases,
        "top3_evidence": {
            "inputName": "广州电视塔", "threshold": 0.6,
            "candidates": top3, "chosen": top3[0]["name"],
            "expectedLevel": "PASS" if top3[0]["similarity"] >= 0.6 else "FAIL",
        },
        "city_mismatch": {
            "inputName": "广州塔",
            "candidate": {"name": "广州塔", "amapPoiId": "B00140WBI1", "cityName": "佛山"},
            "expectedLevel": "WARN", "rule": "R1.2", "note": "同名不同城，R1.2 warn",
        },
        "search_failure": {
            "inputName": "不存在的POI_XYZ", "expectedLevel": "UNKNOWN", "rule": "R1.1",
            "unknownReason": "AMAP_QUOTA", "note": "外部失败→unknown，禁止用空列表冒充",
        },
    }
    write_json("name_normalization_samples.json", out)
    return len(cases)


# ---------------------------------------------------------------- 标注样本

POIS = {
    "陈家祠": ("B00140B59N", 113.245448, 23.127150),
    "广东省博物馆": ("B00140U6L3", 113.326369, 23.114763),
    "广州塔": ("B00140WBI1", 113.324521, 23.106428),
    "白云山": ("B0014014AD", 113.297041, 23.180245),
    "南越王博物院": ("B00140USZS", 113.269853, 23.126878),
    "沙面": ("B0FFHOSSGH", 113.244611, 23.108002),
    "永庆坊": ("B0IUPDSJHU", 113.237495, 23.114821),
    "六榕寺": ("B00140U00B", 113.260083, 23.127887),
    "广东美术馆": ("B00140BDXJ", 113.307228, 23.107950),
    "荔枝湾": ("B00141SCP5", 113.235137, 23.119583),
    "黄埔军校旧址": ("B001408FD2", 113.424710, 23.086062),
    "流花湖公园": ("B00140UFB8", 113.251095, 23.137289),
    "海心沙": ("B00140W60B", 113.325151, 23.111694),
    "广州艺术博物院": ("B0FFKIQ1AR", 113.326168, 23.101076),
    "新河浦历史街区": ("B0IBSSLU04", 113.297486, 23.120275),
    "广州博物馆(镇海楼展区)": ("B00140T14E", 113.269853, 23.126900),
}


def base_trip(transport_mode="TRANSIT", origin=None):
    return {
        "destinationCity": "广州", "startDate": "2026-12-12", "days": 1,
        "pace": "STANDARD", "budgetMin": 100, "budgetMax": 300,
        "tags": ["博物馆", "历史街区"],
        "origin": origin or {"name": "广州南站", "lng": 113.269, "lat": 22.988},
        "transportMode": transport_mode,
        "daySettings": [{"dayNo": 1, "dayStartTime": "09:00"}],
    }


def item(poi_name, order=1, *, city="广州", declared=None, requested=None,
         amap_id=None, poi_name_override=None, transport_mode=None):
    pid, lng, lat = POIS.get(poi_name, ("", None, None))
    if amap_id is not None:
        pid = amap_id
    out = {
        "dayNo": 1, "orderNo": order,
        "poiName": poi_name_override or poi_name,
        "amapPoiId": pid, "lng": lng, "lat": lat,
        "cityName": city, "fixedBooking": False, "mustVisit": False,
    }
    if declared is not None:
        out["declaredCommuteMin"] = declared
    if requested is not None:
        out["requestedStartTime"] = requested
    if transport_mode is not None:
        out["transportMode"] = transport_mode
    return out


def gen_labeled_samples():
    cases = []

    def add(cid, purpose, items, rule, level, evidence, source,
            annotator="陈俊铭(B)", labeled_at=CHECKED, ref_no=1, trip=None):
        cases.append({
            "caseId": cid, "purpose": purpose, "trip": trip or base_trip(), "items": items,
            "expected": [{
                "ruleCode": rule, "level": level,
                "itemRef": {"dayNo": 1, "orderNo": ref_no},
                "evidence": evidence,
            }],
            "source": source, "annotator": annotator, "labeledAt": labeled_at,
        })

    r11 = "Jaro-Winkler 复算 + 高德实测候选"
    # R1.1 PASS × 8
    for cid, inp, cand, note in [
        ("L01", "陈家祠", "陈家祠", "完全一致"),
        ("L02", "广州塔", "广州塔", "完全一致"),
        ("L03", "广东省博物馆", "广东省博物馆", "完全一致"),
        ("L04", "广州电视塔", "广州塔", "旧称 JW=0.751"),
        ("L05", "白云山", "广州市白云山风景名胜区", "短名对全称 JW=0.758"),
        ("L06", "省博物馆", "广东省博物馆", "简称 JW=0.889"),
        ("L07", "沙面", "沙面岛", "包含关系 JW=0.911"),
        ("L08", "荔湾", "荔枝湾", "边界 PASS JW=0.650"),
    ]:
        add(cid, "R1.1 正例：" + note, [item(cand, poi_name_override=inp)],
            "R1.1", "PASS", {
                "inputName": inp, "candidateName": cand,
                "similarity": round(jaro_winkler(inp, cand), 3), "threshold": 0.6,
            }, r11)

    # R1.1 FAIL × 4
    for cid, inp, cand, note in [
        ("L09", "广东民间工艺博物馆", "陈家祠", "别名低相似 JW=0.000"),
        ("L10", "光孝寺", "六榕寺", "边界 FAIL JW=0.556"),
        ("L11", "广州塔", "广东省博物馆", "边界 FAIL JW=0.550"),
        ("L12", "不存在的POI_XYZ", "陈家祠", "虚构地点 JW=0.000"),
    ]:
        add(cid, "R1.1 反例：" + note, [item(cand, poi_name_override=inp)],
            "R1.1", "FAIL", {
                "inputName": inp, "candidateName": cand,
                "similarity": round(jaro_winkler(inp, cand), 3), "threshold": 0.6,
            }, r11)

    # R1.1 UNKNOWN × 2
    for cid, reason in [("L13", "AMAP_QUOTA"), ("L14", "AMAP_TIMEOUT")]:
        add(cid, "R1.1 外部失败：" + reason,
            [item("广州塔", poi_name_override="广州塔未核实")],
            "R1.1", "UNKNOWN", {"unknownReason": reason, "attempts": 3},
            "详设 §8 unknown 原因码")

    # R1.2 PASS × 3 / WARN × 3
    for cid, city, level in [
        ("L15", "广州", "PASS"), ("L16", "广州", "PASS"), ("L17", "广州", "PASS"),
        ("L18", "佛山", "WARN"), ("L19", "深圳", "WARN"), ("L20", "珠海", "WARN"),
    ]:
        add(cid, "R1.2 " + level + "：候选城市=" + city,
            [item("广州塔", city=city)], "R1.2", level,
            {"candidateCity": city, "tripCity": "广州"},
            "详设 §8 R1.2 + 高德实测城市")

    # ---- R2.1 / R2.2：按引擎公式逐项重算（PR#23 第二次 review） ----
    # 引擎 ScheduleEngine/TimelineScheduler 口径：
    #   cursor=dayStart；earliest=cursor+commute+buffer；planned=max(earliest,requested)；
    #   end=planned+duration；cursor=end。任一段路径失败则其后续项时刻置空。
    # 统一 WALKING 口径：actual 取 phase3_commute_samples.json 步行实测，
    # trip.transportMode 与 item.transportMode 均置 WALKING，actual 与 mode 一致。

    # R2.1：判定项在 orderNo=2；origin 与 item1 同点使首段通勤=0，
    #       actual 取 item1→item2 的步行实测段。
    r21 = ("详设 §8 R2.1（|Δ|>10min WARN）+ phase3_commute_samples.json WALKING 实测；"
           "引擎 ScheduleEngine/TimelineScheduler commuteMinutes")
    for cid, frm, to, actual, declared, level in [
        ("L21", "陈家祠", "永庆坊", 32, 30, "PASS"),
        ("L22", "永庆坊", "沙面", 19, 20, "PASS"),
        ("L23", "广东省博物馆", "南越王博物院", 95, 90, "PASS"),
        ("L24", "陈家祠", "永庆坊", 32, 10, "WARN"),
        ("L25", "永庆坊", "沙面", 19, 5, "WARN"),
        ("L26", "广东省博物馆", "南越王博物院", 95, 120, "WARN"),
    ]:
        _, o_lng, o_lat = POIS[frm]
        trip21 = base_trip("WALKING", {"name": frm + "(出发地)", "lng": o_lng, "lat": o_lat})
        add(cid, "R2.1 " + level + "：声明=" + str(declared) + " 实测=" + str(actual) + " (WALKING)",
            [item(frm, transport_mode="WALKING"),
             item(to, order=2, declared=declared, transport_mode="WALKING")],
            "R2.1", level,
            {"declaredCommuteMin": declared, "actualCommuteMin": actual,
             "actualMode": "WALKING", "actualLeg": frm + "→" + to,
             "deltaMin": abs(declared - actual), "thresholdMin": 10},
            r21, ref_no=2, trip=trip21)

    origin_cj = {"name": "陈家祠(出发地)", "lng": 113.245448, "lat": 23.127150}
    walk_trip_cj = base_trip("WALKING", origin_cj)
    add("L27", "R2.1 N/A：无声明通勤",
        [item("陈家祠", transport_mode="WALKING"),
         item("永庆坊", order=2, transport_mode="WALKING")],
        "R2.1", "NA",
        {"declaredCommuteMin": None, "reason": "NO_DECLARATION", "actualMode": "WALKING"},
        r21, ref_no=2, trip=walk_trip_cj)
    add("L28", "R2.1 UNKNOWN：路径失败",
        [item("陈家祠", transport_mode="WALKING"),
         item("永庆坊", order=2, declared=30, transport_mode="WALKING")],
        "R2.1", "UNKNOWN",
        {"unknownReason": "AMAP_TIMEOUT", "attempts": 3, "actualMode": "WALKING"},
        r21, ref_no=2, trip=walk_trip_cj)

    # R2.2：origin=陈家祠 → item1=永庆坊 → item2=沙面，三段全部 WALKING 实测。
    #   earliest1 = 09:00 + 32(origin通勤) + 10(buffer) = 09:42
    #   end1      = 09:42 + 60(永庆坊 duration) = 10:42    （item1 无 requested，planned=earliest）
    #   earliest2 = 10:42 + 19(item1→item2) + 10(buffer) = 11:11
    # requested < 11:11 → FAIL；否则 PASS。非“第一项 09:00 无通勤”的简化假设。
    r22 = ("详设 §8 R2.2（requested<earliest FAIL）+ 引擎 ScheduleEngine/TimelineScheduler "
           "逐项累积；通勤取 phase3_commute_samples.json WALKING 实测")
    chain = {
        "dayStart": "09:00",
        "item1": "永庆坊", "item1OriginCommuteMin": 32,
        "item1CommuteLeg": "陈家祠→永庆坊(WALKING 实测)",
        "item1BufferMin": 10, "item1DurationMin": 60,
        "item1Requested": None, "item1Earliest": "09:42", "item1End": "10:42",
        "item2": "沙面", "item2CommuteMin": 19,
        "item2CommuteLeg": "永庆坊→沙面(WALKING 实测)",
        "item2BufferMin": 10, "item2Earliest": "11:11",
        "formula": ("earliest2 = dayStart(09:00) + origin→item1(32) + buffer(10)"
                    " + item1.duration(60) + item1→item2(19) + buffer(10) = 11:11"),
    }
    for cid, requested, level in [
        ("L29", "11:30", "PASS"), ("L30", "11:11", "PASS"), ("L31", "12:00", "PASS"),
        ("L32", "11:00", "FAIL"), ("L33", "10:30", "FAIL"), ("L34", "11:10", "FAIL"),
    ]:
        ev = dict(chain)
        ev["requestedStartTime"] = requested
        ev["earliestStartTime"] = "11:11"
        add(cid, "R2.2 " + level + "：请求=" + requested + " earliest=11:11",
            [item("永庆坊", transport_mode="WALKING"),
             item("沙面", order=2, requested=requested, transport_mode="WALKING")],
            "R2.2", level, ev, r22, ref_no=2, trip=walk_trip_cj)

    ev35 = dict(chain)
    ev35.update({"requestedStartTime": None, "reason": "NO_REQUEST", "earliestStartTime": "11:11"})
    add("L35", "R2.2 N/A：无请求时刻",
        [item("永庆坊", transport_mode="WALKING"),
         item("沙面", order=2, transport_mode="WALKING")],
        "R2.2", "NA", ev35, r22, ref_no=2, trip=walk_trip_cj)
    ev36 = dict(chain)
    ev36.update({"unknownReason": "AMAP_TIMEOUT", "attempts": 3, "earliestStartTime": None})
    add("L36", "R2.2 UNKNOWN：路径失败导致 earliest 不可算",
        [item("永庆坊", transport_mode="WALKING"),
         item("沙面", order=2, requested="11:30", transport_mode="WALKING")],
        "R2.2", "UNKNOWN", ev36, r22, ref_no=2, trip=walk_trip_cj)

    required = {"caseId", "trip", "items", "expected", "source", "annotator", "labeledAt"}
    assert len(cases) >= 30
    assert all(required <= set(c) for c in cases)
    for rule in ("R1.1", "R1.2", "R2.1", "R2.2"):
        assert any(e["ruleCode"] == rule for c in cases for e in c["expected"])
    # 自洽断言：R2.1 actual 与 WALKING 口径一致；R2.2 earliest 与公式链一致
    for c in cases:
        trip = c["trip"]
        for e in c["expected"]:
            if e["ruleCode"] == "R2.1" and "actualCommuteMin" in e["evidence"]:
                assert trip["transportMode"] == "WALKING"
                assert e["evidence"]["actualMode"] == "WALKING"
            if e["ruleCode"] == "R2.2" and e["evidence"].get("earliestStartTime") == "11:11":
                assert trip["transportMode"] == "WALKING"
                assert "item1OriginCommuteMin" in e["evidence"]
                assert "item2CommuteMin" in e["evidence"]

    coverage = {}
    for c in cases:
        for e in c["expected"]:
            key = e["ruleCode"] + ":" + e["level"]
            coverage[key] = coverage.get(key, 0) + 1

    out = {
        "_meta": {
            "purpose": "B-3.2 联网规则标注样本（PR#23 P0-1 补齐）",
            "ruleset_version": "1.0.0", "labeledAt": CHECKED,
            "reuse_note": "不复用阶段二 C01-C13；本文件独立标注 R1.1/R1.2/R2.1/R2.2，与阶段二 expected 不冲突",
            "schema": "caseId / trip / items / expected[] / source / annotator / labeledAt",
            "recompute_2026_12_12": ("PR#23 第二次 review 重算：R2.1 actual 改 WALKING 实测并与 trip/item.transportMode 对齐；"
                                     "R2.2 earliest 不再写死 10:40，按引擎逐项累积公式 "
                                     "dayStart(09:00)+origin通勤32+buffer10+item1.duration60+item1→item2通勤19+buffer10=11:11，"
                                     "evidence 显式带 actualCommuteMin / earliestStartTime / 逐段链。"),
            "total": len(cases), "coverage": coverage,
        },
        "cases": cases,
    }
    write_json("labeled_samples.json", out)
    return len(cases)


# ---------------------------------------------------------------- 缓存策略

def gen_cache_policy():
    """组长附件 cache_policy_unified.json：6 个规范前缀 × 8 条策略。"""
    out = {
        "_meta": {
            "purpose": "阶段三两层缓存参数（详设 §3 / 表 6-3 CachePrefix 六值统一口径）",
            "prefixes": ["search", "around", "poi", "route", "weather", "regeo"],
            "key_rules": {
                "separator": "|", "list_separator": ",",
                "keyword_norm": "NameUtil.normalize（全角空格→半角、压缩空白、去首尾、小写）",
                "coordinate": "GeoUtil.round6，lng,lat", "empty": "-",
                "page_default": 1, "mode_uppercase": ["WALKING", "DRIVING", "TRANSIT"],
                "transit_requires_city": True,
                "notes": "search=纯文本检索；around=带 center+radius 的周边检索，keyword 同样参与键（around API 支持 keywords）；route 的模式放在键后缀，不作为前缀",
            },
            "tiers": {
                "L1": "进程内 Caffeine（短 TTL，热 Key；可短于 1h）",
                "L2": "Redis / 共享缓存（长 TTL，跨实例；1–24h）",
            },
            "negative_cache_minutes": 30, "qps_per_service": 3,
            "retry_total_attempts": 3, "timeout_seconds": 5,
        },
        "policies": [
            {"prefix": "search", "api": "amap.place.text", "l1_ttl_min": 60,
             "l2_ttl_hours": 24, "negative_ttl_min": 30,
             "key": "city|keyword_norm|types|radius|page",
             "example": "search|广州|陈家祠|140100|3000|1"},
            {"prefix": "around", "api": "amap.place.around", "l1_ttl_min": 60,
             "l2_ttl_hours": 24, "negative_ttl_min": 30,
             "key": "lng|lat|radius|keyword_norm|types|page",
             "example": "around|113.245448|23.127150|3000|陈家祠|140100|1"},
            {"prefix": "poi", "api": "amap.place.detail", "l1_ttl_min": 60,
             "l2_ttl_hours": 24, "negative_ttl_min": 30,
             "key": "amap_poi_id", "example": "poi|B00140B59N"},
            {"prefix": "route", "mode": "WALKING", "api": "amap.direction.walking",
             "l1_ttl_min": 60, "l2_ttl_hours": 12, "negative_ttl_min": 30,
             "key": "WALKING|origin|destination",
             "example": "route|WALKING|113.245448,23.127150|113.237495,23.114821"},
            {"prefix": "route", "mode": "DRIVING", "api": "amap.direction.driving",
             "l1_ttl_min": 60, "l2_ttl_hours": 12, "negative_ttl_min": 30,
             "key": "DRIVING|origin|destination",
             "example": "route|DRIVING|113.245448,23.127150|113.324521,23.106428"},
            {"prefix": "route", "mode": "TRANSIT", "api": "amap.direction.transit",
             "l1_ttl_min": 30, "l2_ttl_hours": 6, "negative_ttl_min": 30,
             "key": "TRANSIT|origin|destination|city",
             "example": "route|TRANSIT|113.245448,23.127150|113.324521,23.106428|广州"},
            {"prefix": "weather", "api": "weather", "l1_ttl_min": 30,
             "l2_ttl_hours": 1, "negative_ttl_min": 30, "key": "city|date",
             "example": "weather|广州|2026-12-12"},
            {"prefix": "regeo", "api": "amap.geocode.regeo", "l1_ttl_min": 60,
             "l2_ttl_hours": 24, "negative_ttl_min": 30, "key": "lng|lat",
             "example": "regeo|113.245448|23.127150"},
        ],
        "config_yaml_hint": {
            "cache": {"ttl-min-hours": 1, "ttl-max-hours": 24,
                      "negative-ttl-minutes": 30},
            "external": {
                "amap": {"timeout-seconds": 5, "retry-total-attempts": 3},
                "llm": {"timeout-seconds": 30, "fallback-template": True},
            },
        },
    }
    write_json("cache_policy.json", out)
    return len(out["policies"])


# ---------------------------------------------------------------- 文本样例

def gen_text_samples():
    out = {
        "_meta": {
            "purpose": "阶段三文本样例：偏好解析 / 生成候选 / 粘贴导入（供 C 3.3 / D 3.4 对齐）",
            "tags_note": "Preferences.tags 使用契约用户标签中文字符串（如 园林 / 博物馆 / 美食）；category_rule_key 到标签的映射由 C/D 处理，不把英文键回填前端",
            "import_syntax": "每行 'Day N：A → B → C'；可选 '(开始 HH:MM)'、'[声明通勤 N 分钟]'；无法识别行→42201 第 N 行：无法识别字段 X",
        },
        "preferences_parse": [
            {"text": "轻松点、别太赶，喜欢园林和博物馆，人均 200 左右",
             "expected": {"pace": "EASY", "budgetMin": 150, "budgetMax": 250,
                          "tags": ["园林", "博物馆"]}},
            {"text": "紧凑一点，一天多跑几个点，预算每人500到800，爱吃吃喝喝",
             "expected": {"pace": "COMPACT", "budgetMin": 500, "budgetMax": 800,
                          "tags": ["美食"]}},
            {"text": "正常节奏，随便逛逛",
             "expected": {"pace": "STANDARD", "budgetMin": 100, "budgetMax": 300,
                          "tags": []}},
        ],
        "generate": [
            {"preferences": {"pace": "EASY", "budgetMin": 150, "budgetMax": 250,
                             "tags": ["博物馆"]},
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
    n_open = gen_open_period_v3()
    n_name = gen_name_samples()
    n_label = gen_labeled_samples()
    n_cache = gen_cache_policy()
    n_text = gen_text_samples()
    print(f"poi_knowledge_25条.csv: {total} 行（新增 {added}）")
    print(f"poi_open_period_v3.csv: {n_open} 行")
    print(f"name_normalization_samples.json: {n_name} cases")
    print(f"labeled_samples.json: {n_label} cases")
    print(f"cache_policy.json: {n_cache} policies")
    print(f"phase3_text_samples.json: {n_text} preference samples")


if __name__ == "__main__":
    main()
