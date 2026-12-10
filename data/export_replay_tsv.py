#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把 violation_samples.json + commute_fixture.json 导出成扁平 TSV，供 Java B26Replay 实跑引擎复验。"""
from __future__ import annotations
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DATA = ROOT / "data"


def _plus_day(date_str: str, n: int) -> str:
    from datetime import date, timedelta
    y, m, dd = map(int, date_str.split("-"))
    return (date(y, m, dd) + timedelta(days=n)).isoformat()


d = json.load(open(DATA / "violation_samples.json", encoding="utf-8"))
fixture = json.load(open(DATA / "commute_fixture.json", encoding="utf-8"))
tm = json.load(open(DATA / "tag_mapping.json", encoding="utf-8"))
common_legs = {l["from"] + ">" + l["to"]: l["minutes"] for l in fixture["legs"]}
tm_poi = tm.get("poiTags", {})
tm_cat = tm.get("categoryTags", {})


def tags_of(pid: str, cat: str | None) -> list[str]:
    explicit = tm_poi.get(pid)
    if explicit:
        return explicit
    return tm_cat.get(cat or "", [])

trips, days, items, legs = [], [], [], []
for c in d["cases"]:
    cid = c["caseId"]
    t = c["trip"]
    trips.append([cid, t["pace"], t.get("budgetMin", ""), t.get("budgetMax", ""),
                  "1" if t.get("origin") else "0", "|".join(t.get("tags", [])), t.get("transportMode", "")])
    for day in c["trip_input"]["days"]:
        dno = day["dayNo"]
        date = c["date"] if dno == 1 else _plus_day(c["date"], dno - 1)
        days.append([cid, dno, date, day["dayStartTime"]])
    for it in c["trip_input"]["items"]:
        h = c.get("engine_hints", {}).get(it["amapPoiId"], {})
        items.append([cid, it["dayNo"], it["orderNo"], it["amapPoiId"], it["poiName"],
                      it.get("lng", ""), it.get("lat", ""), h.get("categoryRuleKey") or "",
                      "|".join(tags_of(it["amapPoiId"], h.get("categoryRuleKey"))),
                      h.get("durationMin") or "", h.get("environment") or "",
                      it.get("requestedStartTime", ""), "1" if it.get("fixedBooking") else "0",
                      "1" if it.get("mustVisit") else "0"])
    # legs：公共 fixture + 该 case 首项 ORIGIN
    case_legs = dict(common_legs)
    for k, v in case_legs.items():
        legs.append([cid, k.split(">", 1)[0], k.split(">", 1)[1], v])

def write(name, rows):
    p = DATA / name
    with open(p, "w", encoding="utf-8", newline="\n") as fh:
        fh.write("\t".join(["col" + str(i) for i in range(len(rows[0]))]) + "\n")
        for r in rows:
            fh.write("\t".join("" if x is None else str(x) for x in r) + "\n")

write("replay_trips.tsv", trips)
write("replay_days.tsv", days)
write("replay_items.tsv", items)
write("replay_legs.tsv", legs)
print(f"trips={len(trips)} days={len(days)} items={len(items)} legs={len(legs)}")
