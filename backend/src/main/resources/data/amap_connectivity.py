#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
T1.10 高德 Key 连通性验证脚本
验证三件事：① POI 搜索 ② 路径规划（步行/驾车） ③ 7 个演示 POI 的真实 typecode/type

用法：
  export AMAP_KEY="你的高德Web服务Key"     # Windows PowerShell: $env:AMAP_KEY="..."
  python integration/amap_connectivity.py

依赖：仅 Python 标准库（urllib），无需 pip install。
配置口径：技术方案 v2.4 §6.6 / D-阶段一交接 §4 —— external.amap.timeout-seconds=5, retry-total-attempts=3
"""

import json
import os
import sys
import time
import urllib.parse
import urllib.request
from datetime import datetime

KEY = os.environ.get("AMAP_KEY", "").strip()
BASE = "https://restapi.amap.com/v3"
TIMEOUT = 5          # 秒，与 external.amap.timeout-seconds 一致
RETRIES = 3          # 与 external.amap.retry-total-attempts 一致
QPS_INTERVAL = 0.4   # 秒，请求间隔；高德个人开发者 Key 默认 QPS≈3，太快会触发 CUQPS_HAS_EXCEEDED_THE_LIMIT

# (展示名, 高德搜索关键词) —— 陈家祠必须用精确名，否则首结果是地铁站(150500)而非景点(140100)
DEMO_POIS = [
    ("陈家祠", "广东民间工艺博物馆"),
    ("广东省博物馆", "广东省博物馆"),
    ("广州塔", "广州塔"),
    ("沙面", "沙面"),
    ("永庆坊", "永庆坊"),
    ("白云山", "广州市白云山风景名胜区"),
    ("南越王博物院", "南越王博物院"),
]


def http_get(path, params):
    """带重试与超时的 GET，返回 (json响应, 耗时毫秒, HTTP状态码)。"""
    params = dict(params)
    params["key"] = KEY
    params["output"] = "json"
    url = BASE + path + "?" + urllib.parse.urlencode(params)
    last_err = None
    for attempt in range(1, RETRIES + 1):
        t0 = time.perf_counter()
        try:
            with urllib.request.urlopen(url, timeout=TIMEOUT) as resp:
                raw = resp.read().decode("utf-8")
                cost = (time.perf_counter() - t0) * 1000
                return json.loads(raw), round(cost, 1), resp.status
        except Exception as e:  # noqa: BLE001
            last_err = e
            cost = (time.perf_counter() - t0) * 1000
            print(f"    [retry {attempt}/{RETRIES}] {type(e).__name__}: {e} ({cost:.0f}ms)")
    return {"status": "0", "info": f"EXCEPTION: {last_err}"}, -1, 0


def check_poi_search():
    print("\n=== ① POI 搜索连通性 ===")
    params = {
        "keywords": "陈家祠",
        "city": "广州",
        "citylimit": "true",
        "offset": 5,
        "page": 1,
        "extensions": "all",
    }
    data, cost, http_code = http_get("/place/text", params)
    ok = data.get("status") == "1" and int(data.get("count", 0)) > 0
    print(f"status={data.get('status')} info={data.get('info')} count={data.get('count')} "
          f"HTTP={http_code} 耗时={cost}ms")
    if ok:
        first = data["pois"][0]
        print(f"  首个结果: {first.get('name')} | id={first.get('id')} | "
              f"typecode={first.get('typecode')} | type={first.get('type')}")
    print(f"结论: {'PASS' if ok else 'FAIL'}")
    return ok, cost, data


def check_direction(origin, destination, mode="walking"):
    print(f"\n=== ② 路径规划连通性（{mode}） ===")
    path = "/direction/walking" if mode == "walking" else "/direction/driving"
    params = {"origin": origin, "destination": destination}
    data, cost, http_code = http_get(path, params)
    ok = data.get("status") == "1"
    print(f"status={data.get('status')} info={data.get('info')} HTTP={http_code} 耗时={cost}ms")
    if ok and data.get("path"):
        p = data["path"][0]
        print(f"  距离={p.get('distance')}m 时长={p.get('duration')}s 步数段={len(p.get('steps', []))}")
    print(f"结论: {'PASS' if ok else 'FAIL'}")
    return ok, cost, data


def check_demo_poi_types():
    """核实 7 个演示 POI 的真实 typecode/type，回填 amap_poi_id 与类别匹配。"""
    print("\n=== ③ 演示 POI 真实 typecode/type 核实 ===")
    results = {}
    for idx, (name, keyword) in enumerate(DEMO_POIS):
        if idx > 0:
            time.sleep(QPS_INTERVAL)  # 控制QPS，避免触发限流
        params = {
            "keywords": keyword,
            "city": "广州",
            "citylimit": "true",
            "offset": 5,
            "page": 1,
            "extensions": "all",
        }
        data, cost, _ = http_get("/place/text", params)
        if data.get("info") == "CUQPS_HAS_EXCEEDED_THE_LIMIT":
            # 命中 QPS 限流：退避后重试一次
            print(f"  {name:<12} -> 触发QPS限流，退避1秒重试...")
            time.sleep(1.0)
            data, cost, _ = http_get("/place/text", params)
        if data.get("status") == "1" and data.get("pois"):
            # 优先选 typecode 以 14(博物馆)/11(风景名胜)/19(地名) 开头的景点类结果，
            # 跳过地铁站(1505)/售票处(0703)/停车场(1509) 等配套 POI
            poi = None
            for p in data["pois"]:
                tc = str(p.get("typecode", ""))
                if tc.startswith(("14", "11", "19")):
                    poi = p
                    break
            if poi is None:
                poi = data["pois"][0]
            results[name] = {
                "amap_poi_id": poi.get("id"),
                "name": poi.get("name"),
                "typecode": poi.get("typecode"),
                "type": poi.get("type"),
                "search_keyword": keyword,
                "cost_ms": cost,
            }
            print(f"  {name:<12} -> id={poi.get('id')} typecode={poi.get('typecode')} "
                  f"type={poi.get('type')} ({cost}ms)")
        else:
            results[name] = {"error": data.get("info"), "cost_ms": cost}
            print(f"  {name:<12} -> FAIL: {data.get('info')}")
    return results


def main():
    if not KEY:
        print("ERROR: 请先设置环境变量 AMAP_KEY（高德开放平台 → 应用管理 → 添加 Key → Web服务）")
        sys.exit(2)
    print(f"开始时间: {datetime.now().isoformat(timespec='seconds')}")
    print(f"Key 前缀: {KEY[:6]}...（已隐藏）  超时={TIMEOUT}s  重试={RETRIES}次")

    ok1, c1, _ = check_poi_search()
    ok2, c2, _ = check_direction("113.264385,23.129112", "113.324520,23.099994")
    types = check_demo_poi_types()
    ok3 = any("amap_poi_id" in v for v in types.values())

    out = {
        "checked_at": datetime.now().isoformat(timespec="seconds"),
        "config": {"timeout_seconds": TIMEOUT, "retry_total_attempts": RETRIES},
        "poi_search": {"pass": ok1, "latency_ms": c1},
        "direction": {"pass": ok2, "latency_ms": c2},
        "demo_poi_types": types,
    }
    out_path = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                            "amap_connectivity_result.json")
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, indent=2)
    print(f"\n结果已写入: {out_path}")
    print("\n=== 总判定 ===")
    print(f"POI 搜索: {'PASS' if ok1 else 'FAIL'}")
    print(f"路径规划: {'PASS' if ok2 else 'FAIL'}")
    print(f"typecode 核实: {'PASS' if ok3 else 'FAIL'}")
    if not (ok1 and ok2 and ok3):
        sys.exit(1)


if __name__ == "__main__":
    main()
