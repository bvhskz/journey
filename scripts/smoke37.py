# -*- coding: utf-8 -*-
"""3.7 真实联网冒烟：验证 NETWORK 阶段 + 真实高德数据 + 缓存生效。

不进 CI，手工执行。Key 只从环境变量读，本脚本不打印 Key。

冷启动提示：L1 是进程内 Caffeine，TRUNCATE 只清 L2。
必须先重启应用再跑，才能测到真正的冷启动。
"""
import io
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request

BASE = "http://localhost:8080"
MYSQL = r"C:\Program Files\MySQL\MySQL Server 9.7\bin\mysql.exe"


def check_keys():
    amap = os.environ.get("AMAP_KEY", "")
    llm = os.environ.get("LLM_API_KEY", "")
    if not amap:
        print("! AMAP_KEY 未设置，无法做真实联网冒烟")
        return False
    print("AMAP_KEY: %s****  (长度 %d)" % (amap[:4], len(amap)))
    print("LLM_API_KEY: %s  (长度 %d)"
          % (llm[:5] + "****" if llm else "(未设置)", len(llm)))
    return True


def call(method, path, body=None):
    data = None
    headers = {}
    if body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as ex:
        raw = ex.read().decode("utf-8")
        try:
            return ex.code, json.loads(raw)
        except ValueError:
            return ex.code, {"raw": raw}


def db_counts():
    """读三张缓存表的行数，用于判断 L1/L2 落库情况。"""
    sql = ("SELECT (SELECT COUNT(*) FROM poi_cache), "
           "(SELECT COUNT(*) FROM route_cache), "
           "(SELECT COUNT(*) FROM poi_search_cache);")
    try:
        out = subprocess.run(
            [MYSQL, "-u", "root", "-p123456", "-P", "3307", "-N", "-e",
             "USE journey; " + sql],
            capture_output=True, text=True, timeout=15).stdout
        for line in out.splitlines():
            line = line.strip()
            if "\t" in line:
                poi, route, search = line.split("\t")
                return "%s / %s / %s  (poi / route / search)" % (poi, route, search)
    except Exception as ex:
        return "(读库失败: %s)" % ex
    return "(无数据)"


TRIP = {
    "destinationCity": "广州",
    "startDate": "2026-12-28",
    "days": 1,
    "pace": "STANDARD",
    "budgetMin": 0,
    "budgetMax": 800,
    "tags": ["博物馆"],
    "origin": {"name": "广州南站", "lng": 113.269, "lat": 22.988},
    "transportMode": "TRANSIT",
}

ITEMS = {
    "days": [{"dayNo": 1, "dayStartTime": "09:00"}],
    "items": [
        {"dayNo": 1, "orderNo": 1, "poiName": "陈家祠", "amapPoiId": "B00140B59N",
         "lng": 113.245448, "lat": 23.12715, "requestedStartTime": "10:30"},
        {"dayNo": 1, "orderNo": 2, "poiName": "沙面", "amapPoiId": "B0FFHOSSGH",
         "lng": 113.243, "lat": 23.108, "requestedStartTime": "13:00"},
        {"dayNo": 1, "orderNo": 3, "poiName": "广州塔", "amapPoiId": "B00140WBI1",
         "lng": 113.324521, "lat": 23.106428, "requestedStartTime": "16:00"},
    ],
    "lock": True,
}


def put_items(trip_id):
    return call("PUT", "/api/trips/%d/items" % trip_id, ITEMS)


def create_trip():
    status, payload = call("POST", "/api/trips", TRIP)
    return (payload.get("data") or {}).get("id")


def run_and_wait(trip_id, label):
    """触发校验并轮询到终态，返回 (阶段序列, 耗时秒, 终态)。"""
    status, payload = call("POST", "/api/trips/%d/validate" % trip_id, {})
    job_id = (payload.get("data") or {}).get("jobId")
    if not job_id:
        print("  [%s] 提交失败: %s" % (label, json.dumps(payload, ensure_ascii=False)))
        return [], 0.0, None

    seen = []
    final = None
    start = time.time()
    for _ in range(600):
        status, payload = call("GET", "/api/validation-jobs/%d" % job_id)
        job = payload.get("data") or {}
        snap = (job.get("status"), job.get("stage"), job.get("progress"))
        if not seen or seen[-1] != snap:
            seen.append(snap)
        if job.get("status") in ("DONE", "PARTIAL", "FAILED", "CANCELLED"):
            final = job
            break
        time.sleep(0.05)
    return seen, time.time() - start, final


def main():
    if not check_keys():
        return 1

    print("\n[0] 缓存表当前行数: %s" % db_counts())

    trip_id = create_trip()
    print("\n[1] POST /api/trips -> tripId=%s" % trip_id)
    if not trip_id:
        return 1
    status, _ = put_items(trip_id)
    print("[2] PUT items -> %s" % status)

    print("\n[3] 第一次校验（冷启动应有 NETWORK 停留）")
    stages1, elapsed1, final1 = run_and_wait(trip_id, "cold")
    print("    阶段序列: %s" % " → ".join(s[1] or "?" for s in stages1))
    print("    耗时: %.2fs  终态: %s" % (elapsed1, (final1 or {}).get("status")))
    print("    缓存表: %s" % db_counts())

    status, payload = call("GET", "/api/trips/%d/report" % trip_id)
    report = payload.get("data") or {}
    findings = report.get("findings") or []

    unknown = [f for f in findings if f.get("level") == "UNKNOWN"]
    rate_limited = [f for f in unknown
                    if (f.get("evidence") or {}).get("unknownReason") == "RATE_LIMITED"]

    print("\n[4] 报告: findings=%d, UNKNOWN=%d, 其中 RATE_LIMITED=%d"
          % (len(findings), len(unknown), len(rate_limited)))
    if rate_limited:
        for f in rate_limited:
            print("    ✗ %s %s" % (f.get("ruleCode"), f.get("itemRef")))
    else:
        print("    ✓ 无 RATE_LIMITED")

    by_rule = {}
    for f in findings:
        by_rule.setdefault(f.get("ruleCode"), []).append(f.get("level"))
    print("\n[5] 规则覆盖:")
    for code in sorted(by_rule):
        print("    %-12s %s" % (code, by_rule[code]))

    versions = report.get("datasourceVersions") or {}
    print("\n[6] datasourceVersions:")
    print("    " + json.dumps(versions, ensure_ascii=False))
    live = versions.get("commute") == "amap@live" and versions.get("poi") == "amap@live"
    print("    %s 数据源标识" % ("✓" if live else "✗"))

    print("\n[7] 通勤与时刻:")
    snapshot = report.get("reportSnapshot") or {}
    for day in snapshot.get("days") or []:
        for item in day.get("items") or []:
            print("    #%s %-8s commute=%s分钟  %s→%s"
                  % (item.get("orderNo"), item.get("poiName"), item.get("commuteMin"),
                     item.get("computedStartTime"), item.get("computedEndTime")))

    print("\n[8] 第二次校验（L1/L2 应全命中，秒回）")
    trip2 = create_trip()
    put_items(trip2)
    stages2, elapsed2, _ = run_and_wait(trip2, "warm")
    print("    阶段序列: %s" % " → ".join(s[1] or "?" for s in stages2))
    print("    耗时: %.2fs" % elapsed2)
    print("    缓存表: %s" % db_counts())

    print("\n" + "=" * 56)
    ok_rate = len(rate_limited) == 0
    ok_live = live
    ok_slow = elapsed1 > 1.0
    print("冷启动无 RATE_LIMITED : %s" % ("✓" if ok_rate else "✗"))
    print("数据源为 amap@live   : %s" % ("✓" if ok_live else "✗"))
    print("冷启动确实调了外部   : %s (%.2fs)" % ("✓" if ok_slow else "✗", elapsed1))
    print("缓存命中更快         : %s (%.2fs vs %.2fs)"
          % ("✓" if elapsed2 < elapsed1 else "✗", elapsed2, elapsed1))
    return 0 if (ok_rate and ok_live) else 2


if __name__ == "__main__":
    sys.exit(main())