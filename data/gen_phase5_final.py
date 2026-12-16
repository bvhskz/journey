#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
B-5.2 数据终审与素材生成器（幂等，无网络，无 Key）。

产出：
  1. data/poi_knowledge_final.json   —— 25 条演示知识库终版（整合坐标/开放时段/闭馆推导/tags）
  2. data/poi_final_audit.json       —— 逐条终审结论 + 汇总（含缺坐标/缺价格等未决项）
  3. data/static_map_manifest.json   —— 静态图兜底素材清单 + 与 C 的路径约定 + demo 坐标/bbox
  4. frontend/public/demo/static-map-day1.svg —— Day1 离线兜底示意图（真实坐标投影）
  5. frontend/public/demo/static-map-day2.svg —— Day2 离线兜底示意图

硬约束：
  - 不写入任何高德 Key / 邀请码 / 带 Key 的 URL（脚本内置脱敏自检）
  - 坐标只取已核实数据，缺的就标注缺失，绝不编造
  - POI 名称一律按 poi_knowledge_25条.csv 的 id→name 官方映射，不采信样本里的自由文本
"""
from __future__ import annotations

import csv
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DATA = ROOT / "data"
PUB_DEMO = ROOT / "frontend" / "public" / "demo"

WD_CN = {0: "周日", 1: "周一", 2: "周二", 3: "周三", 4: "周四", 5: "周五", 6: "周六", 7: "周日"}


def read_csv(name: str):
    with (DATA / name).open(encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def load_json(name: str):
    return json.loads((DATA / name).read_text(encoding="utf-8"))


def collect_known_coords() -> dict[str, dict]:
    """从所有已核实数据汇集 amapPoiId -> 坐标；名称以官方 CSV 为准。"""
    knowledge = read_csv("poi_knowledge_25条.csv")
    official_name = {r["amap_poi_id"]: r["name"] for r in knowledge}
    official_key = {r["amap_poi_id"]: r["poi_key"] for r in knowledge}
    coords: dict[str, dict] = {}

    def put(pid, lng, lat, src):
        if not pid or lng in (None, "") or lat in (None, ""):
            return
        try:
            lng_f, lat_f = float(lng), float(lat)
        except (TypeError, ValueError):
            return
        if pid not in coords:
            coords[pid] = {
                "poiKey": official_key.get(pid),
                "name": official_name.get(pid),
                "lng": lng_f,
                "lat": lat_f,
                "source": src,
            }

    # 演示快照优先（演示 7 点，权威）
    snap = load_json("demo_trip_input_snapshot.json")
    for it in snap["trip_input"]["items"]:
        put(it.get("amapPoiId"), it.get("lng"), it.get("lat"), "demo_trip_input_snapshot.json")

    # 阶段三高德实测样本
    p3 = load_json("connectivity/phase3_amap_samples.json")
    for p in p3.get("poi_search", []):
        put(p.get("amap_poi_id"), p.get("lng"), p.get("lat"), "phase3_amap_samples.json")

    # 替换候选库（含六榕寺/石室圣心等）
    cand = load_json("replacement_candidates.json")
    for t in cand["targets"]:
        for c in t["candidates"]:
            put(c.get("amapPoiId"), c.get("lng"), c.get("lat"), "replacement_candidates.json")

    # 样本数据里的坐标（最后补，名称仍以官方映射覆盖）
    for fn in ("repair_samples.json", "labeled_samples.json"):
        obj = load_json(fn)
        def walk(o):
            if isinstance(o, dict):
                put(o.get("amapPoiId") or o.get("amap_poi_id"), o.get("lng"), o.get("lat"), fn)
                for v in o.values():
                    walk(v)
            elif isinstance(o, list):
                for v in o:
                    walk(v)
        walk(obj)
    return coords


def collect_open_periods() -> dict[str, dict]:
    """按 poi_key 汇总开放时段；closedWeekdays = 0-6 中无开放行的天。"""
    buckets: dict[str, set[int]] = {}
    detail: dict[str, dict[int, dict]] = {}
    for fn in ("poi_open_period_15点.csv", "poi_open_period_v3.csv", "poi_open_period_核实稿.csv"):
        for r in read_csv(fn):
            key = r["poi_key"]
            try:
                wd = int(r["weekday"])
            except ValueError:
                continue
            if wd not in buckets:
                buckets[key] = set()
                detail[key] = {}
            buckets[key].add(wd)
            detail[key][wd] = {
                "open": r["open_time"],
                "close": r["close_time"],
                "lastEntry": r["last_entry_time"],
                "source": r["source"],
                "file": fn,
            }
    out = {}
    for key, days in buckets.items():
        closed = sorted(d for d in range(0, 7) if d not in days)
        out[key] = {
            "closedWeekdays": closed,
            "closedWeekdaysCn": [WD_CN[d] for d in closed],
            "openDays": sorted(days),
            "periods": {str(d): detail[key][d] for d in sorted(days)},
        }
    return out


def collect_tags() -> tuple[dict, dict]:
    tm = load_json("tag_mapping.json")
    poi_tags = tm.get("poiTags", {})
    cat_tags = tm.get("categoryTags", {})
    return poi_tags, cat_tags


def main():
    knowledge = read_csv("poi_knowledge_25条.csv")
    coords = collect_known_coords()
    openp = collect_open_periods()
    poi_tags, cat_tags = collect_tags()

    final_items = []
    audit_items = []
    for r in knowledge:
        pid = r["amap_poi_id"]
        key = r["poi_key"]
        coord = coords.get(pid)
        op = openp.get(key, {})
        tags = poi_tags.get(key) or cat_tags.get(r["category_rule_key"]) or []
        price_known = bool(r["price_min"]) and bool(r["price_max"])
        item = {
            "poiKey": key,
            "amapPoiId": pid,
            "name": r["name"],
            "city": r["city"],
            "categoryRuleKey": r["category_rule_key"],
            "lng": coord["lng"] if coord else None,
            "lat": coord["lat"] if coord else None,
            "coordSource": coord["source"] if coord else None,
            "durationOverrideMin": int(r["duration_override_min"]) if r["duration_override_min"] else None,
            "environmentOverride": r["environment_override"],
            "priceMin": int(r["price_min"]) if price_known else None,
            "priceMax": int(r["price_max"]) if price_known else None,
            "closedWeekdays": op.get("closedWeekdays", []),
            "closedWeekdaysCn": op.get("closedWeekdaysCn", []),
            "closedDatesJson": json.loads(r["closed_dates_json"] or "[]"),
            "tags": tags,
            "openPeriods": op.get("periods", {}),
            "confidence": r["confidence"],
            "checkedAt": r["checked_at"],
            "source": r["source"],
            "rulesetVersion": r["ruleset_version"],
        }
        final_items.append(item)

        # 终审维度核对
        dims = {
            "name": bool(r["name"]),
            "amapPoiId": bool(pid),
            "category": bool(r["category_rule_key"]),
            "coord": bool(coord),
            "duration": bool(r["duration_override_min"]),
            "price": price_known,
            "openPeriod": bool(op.get("periods")),
            "source": bool(r["source"]),
        }
        missing = [k for k, v in dims.items() if not v]
        audit_items.append({
            "poiKey": key,
            "amapPoiId": pid,
            "name": r["name"],
            "confidence": r["confidence"],
            "dimensions": dims,
            "missingDimensions": missing,
            "verdict": "PASS" if not missing else "PASS_WITH_NOTES",
            "note": (
                "缺实测坐标（有真实高德 ID，可后续补采，不阻塞演示）" if "coord" in missing else
                "价格未核实，保留 null 由 DB 兜底" if "price" in missing else ""
            ),
        })

    # ---- 终版知识库 ----
    final_doc = {
        "_meta": {
            "purpose": "B-5.2 演示数据终版：25 条全核实 POI，整合坐标/开放时段/闭馆推导/tags",
            "builtBy": "B（陈俊铭）",
            "rulesetVersion": "1.0.0",
            "schemaNote": "坐标取已核实数据，缺失为 null 不编造；closedWeekdays 由开放时段缺行推导（0=周日,1=周一..6=周六）；tags 按 tag_mapping.json poiTags>categoryTags 策略",
            "total": len(final_items),
            "withCoord": sum(1 for i in final_items if i["lng"] is not None),
            "withoutCoord": sum(1 for i in final_items if i["lng"] is None),
            "highConfidence": sum(1 for i in final_items if i["confidence"] == "HIGH"),
            "mediumConfidence": sum(1 for i in final_items if i["confidence"] == "MEDIUM"),
            "noRealKeyOrInviteCode": True,
        },
        "items": final_items,
    }
    (DATA / "poi_knowledge_final.json").write_text(
        json.dumps(final_doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    # ---- 终审结论 ----
    audit_doc = {
        "_meta": {
            "purpose": "B-5.2 数据终审结论：逐条维度核对 + 汇总 + 未决项",
            "total": len(audit_items),
            "allPass": all(a["verdict"] == "PASS" for a in audit_items),
            "pass": sum(1 for a in audit_items if a["verdict"] == "PASS"),
            "passWithNotes": sum(1 for a in audit_items if a["verdict"] == "PASS_WITH_NOTES"),
            "missingCoordCount": sum(1 for a in audit_items if "coord" in a["missingDimensions"]),
            "missingPriceCount": sum(1 for a in audit_items if "price" in a["missingDimensions"]),
            "frozen": True,
            "frozenNote": "终审后本数据口径冻结；阶段六仅修缺陷，口径变更须先改详设§3基线表",
        },
        "findings": [
            {
                "id": "AUDIT-01",
                "severity": "P1",
                "title": "样本里 B00140U00B 的历史名称错配",
                "detail": "labeled_samples.json 的 L10 把 amapPoiId=B00140U00B 标为「光孝寺」，"
                          "但阶段三高德实测样本与官方 poi_knowledge_25条.csv 均确认该 ID 为「六榕寺」"
                          "（光孝寺为 B00140BAAA）。坐标 113.260083,23.127887 属六榕寺。",
                "resolution": "终版 poi_knowledge_final.json 一律按官方 id→name 映射：B00140U00B=六榕寺并落其坐标；"
                              "B00140BAAA=光孝寺，因无实测坐标标 null。未改动已合并的阶段三样本，仅在本终审记录。",
            },
            {
                "id": "AUDIT-02",
                "severity": "P2",
                "title": "7 条 POI 缺实测坐标",
                "detail": "越秀公园/中山纪念堂/北京路/粤剧艺术博物馆/广州博物馆/光孝寺/赵少昂旧居："
                          "有真实高德 ID 与来源，但未落 lng/lat。",
                "resolution": "终版坐标标 null 并在 audit 标 PASS_WITH_NOTES，不编造；均不在演示 7 点内，不阻塞 M6 演示。"
                              "如需进静态图可后续补采，届时按口径变更流程更新。",
            },
            {
                "id": "AUDIT-03",
                "severity": "P2",
                "title": "3 条 POI 价格未核实",
                "detail": "广东美术馆/黄埔军校旧址/广州艺术博物院 price 留空。",
                "resolution": "终版 priceMin/priceMax 标 null（对应 DB null），R4.2 按『价格缺失→UNKNOWN』口径处理，不填假值。",
            },
        ],
        "items": audit_items,
    }
    (DATA / "poi_final_audit.json").write_text(
        json.dumps(audit_doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    # ---- 静态图兜底素材 ----
    snap = load_json("demo_trip_input_snapshot.json")
    items = snap["trip_input"]["items"]
    by_day: dict[int, list] = {1: [], 2: []}
    for it in items:
        by_day[it["dayNo"]].append({
            "orderNo": it["orderNo"],
            "amapPoiId": it["amapPoiId"],
            "name": it["poiName"],
            "lng": it["lng"],
            "lat": it["lat"],
            "requestedStartTime": it.get("requestedStartTime"),
            "mustVisit": it.get("mustVisit", False),
            "fixedBooking": it.get("fixedBooking", False),
        })
    all_lng = [p["lng"] for day in by_day.values() for p in day]
    all_lat = [p["lat"] for day in by_day.values() for p in day]
    bbox = {
        "minLng": round(min(all_lng) - 0.008, 6),
        "maxLng": round(max(all_lng) + 0.008, 6),
        "minLat": round(min(all_lat) - 0.008, 6),
        "maxLat": round(max(all_lat) + 0.008, 6),
    }
    manifest = {
        "_meta": {
            "purpose": "B-5.2 静态地图兜底素材清单与 C 端接入约定（契约 v5 static-map 失败降级）",
            "builtBy": "B（陈俊铭）",
            "noKey": True,
            "keyNote": "素材为离线 SVG 示意图，不含高德 Key、邀请码或带 Key 的 URL；Key 只在后端服务端使用",
        },
        "contractRef": "GET /api/trips/{id}/static-map?runId={runId}&dayNo={dayNo} 成功返回 image/png；失败（40401）由前端降级到本兜底素材",
        "publicPathBase": "/demo/",
        "files": [
            {"dayNo": 1, "path": "/demo/static-map-day1.svg", "file": "frontend/public/demo/static-map-day1.svg"},
            {"dayNo": 2, "path": "/demo/static-map-day2.svg", "file": "frontend/public/demo/static-map-day2.svg"},
        ],
        "usageForC": "<img src=\"/demo/static-map-dayN.svg\" alt=\"地图暂不可用\" />（N=1/2；static-map 接口失败或 Key 未配置时降级显示）",
        "bbox": bbox,
        "demoPoints": by_day,
        "demoRunHint": {
            "runId": "以演示实际 runId 为准（动态）",
            "dayNoRange": "1-2",
            "note": "兜底素材按 dayNo 对应；runId 缺省由契约取最近一次运行",
        },
    }
    (DATA / "static_map_manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    PUB_DEMO.mkdir(parents=True, exist_ok=True)
    for day_no in (1, 2):
        svg = render_svg(day_no, by_day[day_no], bbox)
        (PUB_DEMO / f"static-map-day{day_no}.svg").write_text(svg, encoding="utf-8")

    # ---- 脱敏自检：全产物不得出现 Key / 邀请码 / 带 Key 的 URL ----
    secrets = []
    for f in [DATA / "poi_knowledge_final.json", DATA / "poi_final_audit.json",
              DATA / "static_map_manifest.json", PUB_DEMO / "static-map-day1.svg",
              PUB_DEMO / "static-map-day2.svg"]:
        txt = f.read_text(encoding="utf-8")
        for pat in [r"bc7c72[0-9a-f]{10,}", r"sk-[0-9a-zA-Z]{16,}", r"[?&]key=", r"invite[-_ ]?code\s*[:=]\s*\S+"]:
            if re.search(pat, txt, re.I):
                secrets.append(f"{f.name}:{pat}")
    assert not secrets, f"脱敏自检失败: {secrets}"

    print(f"[B-5.2] 终版知识库 {len(final_items)} 条（有坐标 {final_doc['_meta']['withCoord']} / 无坐标 {final_doc['_meta']['withoutCoord']}）")
    print(f"[B-5.2] 终审 PASS {audit_doc['_meta']['pass']} / PASS_WITH_NOTES {audit_doc['_meta']['passWithNotes']}"
          f"（缺坐标 {audit_doc['_meta']['missingCoordCount']} / 缺价格 {audit_doc['_meta']['missingPriceCount']}）")
    print(f"[B-5.2] 兜底素材 2 张 SVG + manifest，bbox={bbox}")
    print("[B-5.2] 脱敏自检通过（无 Key/邀请码/带 Key URL）")


def render_svg(day_no: int, points: list, bbox: dict) -> str:
    """用真实坐标线性投影画离线兜底路线示意图（黑白友好，无 Key）。"""
    W, H = 800, 560
    pad_l, pad_r, pad_t, pad_b = 70, 40, 96, 92
    x0, x1 = bbox["minLng"], bbox["maxLng"]
    y0, y1 = bbox["minLat"], bbox["maxLat"]

    def px(lng):
        return pad_l + (lng - x0) / (x1 - x0) * (W - pad_l - pad_r)

    def py(lat):
        return H - pad_b - (lat - y0) / (y1 - y0) * (H - pad_t - pad_b)

    pts = [(px(p["lng"]), py(p["lat"]), p) for p in points]
    path = " ".join(f"{'M' if i == 0 else 'L'}{x:.1f},{y:.1f}" for i, (x, y, _) in enumerate(pts))

    parts = [
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {W} {H}" width="{W}" height="{H}" font-family="sans-serif">',
        f'<rect x="0" y="0" width="{W}" height="{H}" fill="#ffffff"/>',
        f'<rect x="8" y="8" width="{W-16}" height="{H-16}" fill="none" stroke="#333" stroke-width="2"/>',
        f'<text x="{W/2}" y="42" text-anchor="middle" font-size="24" font-weight="bold" fill="#111">广州两日游 · Day {day_no} 行程示意</text>',
        f'<text x="{W/2}" y="68" text-anchor="middle" font-size="13" fill="#555">离线兜底素材 · 坐标来自高德 POI 实测 · 非地图瓦片 · 不含 API Key</text>',
    ]
    # 网格
    for i in range(1, 5):
        gx = pad_l + (W - pad_l - pad_r) * i / 5
        gy = H - pad_b - (H - pad_t - pad_b) * i / 5
        parts.append(f'<line x1="{gx:.1f}" y1="{pad_t}" x2="{gx:.1f}" y2="{H-pad_b}" stroke="#eee" stroke-width="1"/>')
        parts.append(f'<line x1="{pad_l}" y1="{gy:.1f}" x2="{W-pad_r}" y2="{gy:.1f}" stroke="#eee" stroke-width="1"/>')
    # 路线
    parts.append(f'<path d="{path}" fill="none" stroke="#444" stroke-width="2.5" stroke-dasharray="6 4"/>')
    # 点位
    for idx, (x, y, p) in enumerate(pts, start=1):
        parts.append(f'<circle cx="{x:.1f}" cy="{y:.1f}" r="13" fill="#111" stroke="#fff" stroke-width="2"/>')
        parts.append(f'<text x="{x:.1f}" y="{y+5:.1f}" text-anchor="middle" font-size="13" font-weight="bold" fill="#fff">{idx}</text>')
        label = f'{idx}. {p["name"]}'
        # 交替标注左右，避免重叠
        anchor = "start" if idx % 2 else "end"
        lx = x + 20 if idx % 2 else x - 20
        parts.append(f'<text x="{lx:.1f}" y="{y-12:.1f}" text-anchor="{anchor}" font-size="14" fill="#111">{label}</text>')
        t = p.get("requestedStartTime") or ""
        flags = []
        if p.get("mustVisit"):
            flags.append("必去")
        if p.get("fixedBooking"):
            flags.append("固定预约")
        sub = " / ".join(flags)
        parts.append(f'<text x="{lx:.1f}" y="{y+4:.1f}" text-anchor="{anchor}" font-size="11" fill="#666">{t} {sub}</text>')
    # 图例/脚注
    parts.append(f'<text x="{pad_l}" y="{H-40}" font-size="12" fill="#555">序号=行程顺序；虚线=游览顺序；★必去项；本图仅作接口失败时的演示兜底。</text>')
    parts.append(f'<text x="{pad_l}" y="{H-20}" font-size="11" fill="#888">bbox: lng [{x0:.4f},{x1:.4f}] lat [{y0:.4f},{y1:.4f}] · B-5.2</text>')
    parts.append('</svg>')
    return "\n".join(parts) + "\n"


if __name__ == "__main__":
    main()
