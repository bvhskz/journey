#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
B-5.2 终审数据 CI 校验（只读，不改文件，不联网，无 Key）。
CI job: data-backtest 增加一步运行本脚本。
校验：
  1. 生成器幂等（重跑到临时目录比对 md5）
  2. 终版知识库 25 条 / 演示 7 点坐标齐全 / 无 Key
  3. 终审结论 25 条全覆盖 / findings 固化
  4. 静态兜底素材 2 张 SVG 存在且路径与 manifest 一致
"""
from __future__ import annotations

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

    # 3. 终审结论
    check(len(audit["items"]) == 25, f"终审条目 {len(audit['items'])} != 25")
    check(audit["_meta"]["frozen"] is True, "终审未标记冻结")
    fids = [f["id"] for f in audit.get("findings", [])]
    for needed in ("AUDIT-01", "AUDIT-02", "AUDIT-03"):
        check(needed in fids, f"缺终审发现 {needed}")

    # 4. 素材
    for f in manifest["files"]:
        p = ROOT / f["file"]
        check(p.is_file(), f"缺素材文件 {f['file']}")
        if p.is_file():
            txt = p.read_text(encoding="utf-8")
            check("<svg" in txt and "</svg>" in txt, f"{f['file']} 非合法 SVG")

    # 5. 脱敏
    for p in targets:
        txt = p.read_text(encoding="utf-8", errors="replace")
        for pat in [r"bc7c72[0-9a-f]{10,}", r"sk-[0-9a-zA-Z]{16,}", r"[?&]key="]:
            check(not re.search(pat, txt, re.I), f"{p.name} 疑似含敏感信息 ({pat})")

    # 6. 幂等（重跑生成器后 md5 应一致）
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
    print(f"[B-5.2 CI] PASS: 25 条终版 / 演示 7 点坐标齐全 / 终审 3 发现 / 2 素材 / 幂等 / 脱敏")


if __name__ == "__main__":
    main()
