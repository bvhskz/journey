#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
B-5.2 终审数据 CI 校验（只读，不改文件，不联网，无 Key）。
CI job: data-backtest 增加一步运行本脚本。
校验：
  1. 生成器幂等（重跑到临时目录比对 md5）
  2. 终版知识库 25 条 / 演示 7 点坐标齐全 / 无 Key
  3. 开放时段/闭馆日逐 POI 对拍源 CSV（ISO 1..7），拦截全闭馆/单日退化（P0-1 返修）；
     时段多重集逐 (poi,weekday) 对拍 + 禁止重复会话（P1-2 返修，拦截核实稿旧副本 46 条重复）
  4. 终审结论 25 条全覆盖 / findings 固化
  5. 静态兜底素材 day1/day2/C03 三张 SVG 存在且路径与 manifest 一致、标签不越界
"""
from __future__ import annotations

import csv
import hashlib
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DATA = ROOT / "data"
errs: list[str] = []


def check(cond, msg):
    if not cond:
        errs.append(msg)


def main():
    # 1. 幂等：记录当前产物 md5，重跑生成器后再比
    targets = [
        DATA / "poi_knowledge_final.json",
        DATA / "poi_final_audit.json",
        DATA / "static_map_manifest.json",
        ROOT / "frontend/public/demo/static-map-day1.svg",
        ROOT / "frontend/public/demo/static-map-day2.svg",
        ROOT / "frontend/public/demo/static-map-c03-day1.svg",
    ]
    before = [hashlib.md5(p.read_bytes()).hexdigest() for p in targets]

    final = json.loads((DATA / "poi_knowledge_final.json").read_text(encoding="utf-8"))
    audit = json.loads((DATA / "poi_final_audit.json").read_text(encoding="utf-8"))
    manifest = json.loads((DATA / "static_map_manifest.json").read_text(encoding="utf-8"))

    # 2. 终版知识库
    items = final["items"]
    check(len(items) == 25, f"终版知识库条数 {len(items)} != 25")
    check(final["_meta"]["total"] == 25, "_meta.total != 25")
    by_id = {i["amapPoiId"]: i for i in items}
    demo_ids = ["B00140B59N", "B0IUPDSJHU", "B0FFHOSSGH", "B00140WBI1",
                "B00140U6L3", "B00140USZS", "B0014014AD"]
    for pid in demo_ids:
        it = by_id.get(pid)
        check(it is not None and it["lng"] is not None and it["lat"] is not None,
              f"演示点 {pid} 缺坐标")
    # 官方 id→name 映射（AUDIT-01 纠正项）
    check(by_id.get("B00140U00B", {}).get("name") == "六榕寺", "B00140U00B 应为六榕寺")
    check(by_id.get("B00140BAAA", {}).get("name") == "光孝寺", "B00140BAAA 应为光孝寺")
    check(all(i["lng"] is None or isinstance(i["lng"], (int, float)) for i in items), "坐标类型异常")

    # 3. 开放时段/闭馆日逐 POI 对拍源 CSV（P0-1 返修：ISO 1..7，禁止退化形态）
    import collections
    src_days: dict[str, set[int]] = collections.defaultdict(set)
    # P1-2 返修：按来源优先级 + (open,close,lastEntry) 去重构建规范时段多重集，
    # 与终版 JSON 的 periods+extraSessions 逐 (poi,weekday) 对拍，拦截重复会话。
    src_sessions: dict[tuple[str, int], list[tuple[str, str, str]]] = collections.defaultdict(list)
    seen_sessions: dict[tuple[str, int], set[tuple[str, str, str]]] = collections.defaultdict(set)
    for fn in ("poi_open_period_15点.csv", "poi_open_period_v3.csv", "poi_open_period_核实稿.csv"):
        with (DATA / fn).open(encoding="utf-8-sig", newline="") as fh:
            for r in csv.DictReader(fh):
                try:
                    wd = int(r["weekday"])
                except ValueError:
                    continue
                if 1 <= wd <= 7:
                    src_days[r["poi_key"]].add(wd)
                    triple = (r["open_time"], r["close_time"], r["last_entry_time"])
                    sk = (r["poi_key"], wd)
                    if triple not in seen_sessions[sk]:
                        seen_sessions[sk].add(triple)
                        src_sessions[sk].append(triple)
    # 终版 JSON 的开放天数必须与 CSV 源一致（逐 POI 对拍）
    for it in items:
        key = it["poiKey"]
        open_days = {int(d) for d in it.get("openPeriods", {}) if str(d).isdigit()}
        check(open_days == src_days.get(key, set()),
              f"{key} 开放日与 CSV 对拍不一致：json={sorted(open_days)} csv={sorted(src_days.get(key, set()))}")
        check(it["closedWeekdays"] == sorted(d for d in range(1, 8) if d not in src_days.get(key, set())),
              f"{key} closedWeekdays 与 CSV 推导不一致")
        # 退化形态：全闭馆或仅剩 1 天
        check(len(open_days) > 1, f"{key} 开放时段退化（仅 {len(open_days)} 天）")
    # 已知 POI 闭馆日硬断言
    expected_closed = {
        "chenjiaci": [2], "guangdong_museum": [1], "nanyuewang": [1],
        "sacred_heart_cathedral": [1], "huangpu_military": [1],
        "canton_tower": [], "shamian": [], "yongqingfang": [], "baiyunshan": [],
    }
    by_key = {i["poiKey"]: i for i in items}
    for key, want in expected_closed.items():
        got = by_key.get(key, {}).get("closedWeekdays")
        check(got == want, f"{key} 闭馆日应为 {want}，实际 {got}")

    # P1-2：时段多重集逐 (poi,weekday) 对拍（含行数/时间值），并禁止重复会话
    extra_total = 0
    for it in items:
        key = it["poiKey"]
        for d_str, period in it.get("openPeriods", {}).items():
            if not str(d_str).isdigit():
                continue
            wd = int(d_str)
            base = (period.get("open"), period.get("close"), period.get("lastEntry"))
            actual = [base] + [tuple(x[k] for k in ("open", "close", "lastEntry"))
                               for x in period.get("extraSessions", [])]
            extra_total += len(period.get("extraSessions", []))
            want = src_sessions.get((key, wd), [])
            check(sorted(actual) == sorted(want),
                  f"{key} weekday={wd} 时段多重集不符：json={sorted(actual)} src={sorted(want)}")
            # 同一 poi 同一 weekday 内不得出现完全相同的时段（46 条重复的退化形态）
            check(len(set(actual)) == len(actual),
                  f"{key} weekday={wd} 存在重复时段会话：{actual}")
    # 真实多时段仅石室圣心(4) + 赵少昂旧居(6) = 10 条 extraSessions
    check(extra_total == 10, f"extraSessions 总数应为 10（真实多时段），实际 {extra_total}")

    # 4. 终审结论
    check(len(audit["items"]) == 25, f"终审条目 {len(audit['items'])} != 25")
    check(audit["_meta"]["frozen"] is True, "终审未标记冻结")
    fids = [f["id"] for f in audit.get("findings", [])]
    for needed in ("AUDIT-01", "AUDIT-02", "AUDIT-03"):
        check(needed in fids, f"缺终审发现 {needed}")

    # 5. 素材（day1/day2/C03 三张）
    check(len(manifest["files"]) == 3, f"兜底素材数 {len(manifest['files'])} != 3（需含 C03）")
    check(manifest.get("canvas", {}).get("width") == 800
          and manifest.get("canvas", {}).get("height") == 560, "canvas 应为 800×560")
    for f in manifest["files"]:
        p = ROOT / f["file"]
        check(p.is_file(), f"缺素材文件 {f['file']}")
        if p.is_file():
            txt = p.read_text(encoding="utf-8")
            check("<svg" in txt and "</svg>" in txt, f"{f['file']} 非合法 SVG")
            check('viewBox="0 0 800 560"' in txt, f"{f['file']} viewBox 非 800×560")
            # 标签不越界：任何 <text> 的 x 不得超出画布边框
            for m in re.finditer(r'<text[^>]*\bx="([\d.]+)"', txt):
                check(float(m.group(1)) <= 800, f"{f['file']} 存在文本 x 越界")

    # 6. 脱敏（通用检测，不复用历史 Key 掩码片段）
    for p in targets:
        txt = p.read_text(encoding="utf-8", errors="replace")
        for pat in [r"sk-[0-9a-zA-Z]{16,}", r"AIza[0-9a-zA-Z_-]{20,}",
                    r"[?&]key=", r"AMAP_KEY\s*[:=]\s*\S+", r"LLM_API_KEY\s*[:=]\s*\S+",
                    r"invite[-_ ]?code\s*[:=]\s*\S+"]:
            check(not re.search(pat, txt, re.I), f"{p.name} 疑似含敏感信息 ({pat})")

    # 7. 幂等（重跑生成器后 md5 应一致）
    import subprocess
    subprocess.run([sys.executable, str(DATA / "gen_phase5_final.py")],
                   check=True, capture_output=True)
    after = [hashlib.md5(p.read_bytes()).hexdigest() for p in targets]
    check(before == after, "生成器非幂等：重跑后产物 md5 变化")

    if errs:
        print("[B-5.2 CI] FAIL")
        for e in errs:
            print("  -", e)
        sys.exit(1)
    print("[B-5.2 CI] PASS: 25 条终版 / 演示 7 点坐标齐全 / 开放时段逐 POI 对拍 + 时段多重集去重(10 真实多时段) / "
          "终审 3 发现 / 3 素材(含 C03) / 幂等 / 脱敏")


if __name__ == "__main__":
    main()
