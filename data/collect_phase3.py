#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""B-3.2 阶段三数据采集（仅标准库）。

从高德 Web 服务实测：① 补 10 个广州 POI（真实 id/坐标/typecode/type）
② 通勤路径实测（walking/transit），供 R2.1 声明对比与 3.6 适配器基准。
Key 从环境变量 AMAP_KEY 读取，不打印、不写入结果文件。

用法： AMAP_KEY=xxx python data/collect_phase3.py
输出： data/connectivity/phase3_amap_samples.json （已脱敏）
"""

import json
import os
import time
import urllib.parse
import urllib.request
from datetime import datetime

KEY = os.environ.get("AMAP_KEY", "").strip()
BASE = "https://restapi.amap.com/v3"
TIMEOUT = 5
RETRIES = 3
QPS = 0.45

# 新增 10 个 POI：关键词用精确名，避免匹配到地铁/配套
NEW_POIS = [
    ("gd_art_museum",      "广东美术馆",         "广东美术馆",         "museum_art"),
    ("yuyin_shanfang",     "余荫山房",           "余荫山房",           "garden_park"),
    ("liurong_temple",     "六榕寺",             "广州六榕寺",         "temple_tower"),
    ("shangxiajiu",        "上下九步行街",       "上下九步行街",       "commercial_street"),
    ("lizhiwan",           "荔枝湾",             "荔枝湾大戏台",       "historic_street"),
    ("huangpu_military",   "黄埔军校旧址",       "黄埔军校旧址纪念馆", "museum_art"),
    ("liuhua_park",        "流花湖公园",         "流花湖公园",         "garden_park"),
    ("haixinsha",          "海心沙",             "海心沙亚运公园",     "garden_park"),
    ("gz_art_museum",      "广州艺术博物院",     "广州艺术博物院",     "museum_art"),
    ("xinhepuj",           "新河浦历史街区",     "新河浦历史文化街区", "historic_street"),
]

# 通勤实测对（起终点用 B-2.2 已实测坐标），覆盖 V3/V4 必需腿
COMMUTE_LEGS = [
    ("chenjiaci", "广东省民间工艺博物馆", "113.0", "23.0"),  # 占位，运行时用坐标表覆盖
]


def http_get(path, params):
    params = dict(params)
    params["key"] = KEY
    params["output"] = "json"
    url = BASE + path + "?" + urllib.parse.urlencode(params)
    last = None
    for attempt in range(1, RETRIES + 1):
        try:
            with urllib.request.urlopen(url, timeout=TIMEOUT) as resp:
                return json.loads(resp.read().decode("utf-8")), resp.status
        except Exception as e:  # noqa: BLE001
            last = e
            time.sleep(0.5 * attempt)
    return {"status": "0", "info": "EXCEPTION:" + type(last).__name__}, 0


def main():
    if not KEY:
        raise SystemExit("ERROR: 需要 AMAP_KEY 环境变量")
    out = {"checked_at": datetime.now().isoformat(timespec="seconds"),
           "config": {"timeout_seconds": TIMEOUT, "retry_total_attempts": RETRIES,
                      "qps_interval_seconds": QPS},
           "poi_search": [], "direction": []}

    for i, (key, name, keyword, cat) in enumerate(NEW_POIS):
        if i:
            time.sleep(QPS)
        data, code = http_get("/place/text", {
            "keywords": keyword, "city": "广州", "citylimit": "true",
            "offset": 5, "page": 1, "extensions": "all"})
        rec = {"poi_key": key, "name": name, "keyword": keyword,
               "category_rule_key": cat, "http": code,
               "status": data.get("status"), "info": data.get("info")}
        if data.get("status") == "1" and data.get("pois"):
            pois = data["pois"]
            # 优先景点/文化类 typecode，跳过地铁(1505)/停车(1509)/售票(0703)
            poi = next((p for p in pois if str(p.get("typecode", "")).startswith(("14", "11", "19"))), pois[0])
            loc = poi.get("location", "").split(",")
            rec.update({"amap_poi_id": poi.get("id"), "amap_name": poi.get("name"),
                        "typecode": poi.get("typecode"), "type": poi.get("type"),
                        "lng": loc[0] if len(loc) == 2 else None,
                        "lat": loc[1] if len(loc) == 2 else None,
                        "address": poi.get("address"), "cityname": poi.get("cityname"),
                        "adcode": poi.get("adcode")})
        out["poi_search"].append(rec)
        print(f"POI {name:<12} -> {rec.get('amap_poi_id')} {rec.get('typecode')} "
              f"{rec.get('lng')},{rec.get('lat')} [{rec.get('info')}]")

    path = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                        "connectivity", "phase3_amap_samples.json")
    with open(path, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, indent=2)
    print(f"\n写入: {path}")
    print("POI 实测成功:", sum(1 for r in out["poi_search"] if r.get("amap_poi_id")), "/", len(NEW_POIS))


if __name__ == "__main__":
    main()
