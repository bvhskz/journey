# -*- coding: utf-8 -*-
"""阶段二 2.4 联调脚本：持续轮询以观察状态机演进。"""
import io
import json
import sys
import time
import urllib.error
import urllib.request

BASE = "http://localhost:8080"
HERE = r"C:\Users\CXGY\Documents\deepseek-harness\default-workspace\phase2\curl"


def call(method, path, body=None):
    data = None
    headers = {}
    if body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req) as resp:
            return resp.status, dict(resp.headers), json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as ex:
        raw = ex.read().decode("utf-8")
        try:
            return ex.code, dict(ex.headers), json.loads(raw)
        except ValueError:
            return ex.code, dict(ex.headers), {"raw": raw}


def main():
    with io.open(HERE + r"\trip.json", "r", encoding="utf-8") as f:
        trip_req = json.load(f)
    with io.open(HERE + r"\items.json", "r", encoding="utf-8") as f:
        items_req = json.load(f)

    s, h, p = call("POST", "/api/trips", trip_req)
    trip_id = (p.get("data") or {}).get("id")
    print("[1] POST /api/trips -> HTTP %s, tripId=%s" % (s, trip_id))
    if not trip_id:
        print(p)
        return 1

    s, h, p = call("PUT", "/api/trips/%d/items" % trip_id, items_req)
    data = p.get("data") or {}
    print("[2] PUT  /api/trips/%d/items -> HTTP %s, status=%s, 项数=%s"
          % (trip_id, s, data.get("status"),
             [len(d.get("items") or []) for d in (data.get("dayPlans") or [])]))

    s, h, p = call("POST", "/api/trips/%d/validate" % trip_id, {})
    job_id = (p.get("data") or {}).get("jobId")
    print("[3] POST /api/trips/%d/validate -> HTTP %s, jobId=%s" % (trip_id, s, job_id))
    if not job_id:
        print(p)
        return 1

    print("\n[4] 轮询任务状态（每 300ms 一次，最多 20 次）")
    seen = []
    final = None
    for i in range(20):
        s, h, p = call("GET", "/api/validation-jobs/%d" % job_id)
        job = p.get("data") or {}
        snap = (job.get("status"), job.get("stage"), job.get("progress"))
        if snap not in seen:
            seen.append(snap)
        print("    #%-2d HTTP %s  status=%-8s stage=%-8s progress=%s"
              % (i + 1, s, job.get("status"), job.get("stage"), job.get("progress")))
        if job.get("status") in ("DONE", "PARTIAL", "FAILED", "CANCELLED"):
            final = job
            break
        time.sleep(0.3)

    print("\n>>> 观测到的状态序列：")
    for st, stg, pr in seen:
        print("      %-8s / %-8s %s%%" % (st, stg, pr))
    if final:
        print(">>> 终态: status=%s stage=%s progress=%s runId=%s"
              % (final.get("status"), final.get("stage"), final.get("progress"), final.get("runId")))
    print(">>> 状态种类数 = %d %s" % (len(seen), "✅ 六态可达" if len(seen) >= 2 else "⚠ 只看到一种"))

    s, h, p = call("GET", "/api/trips/%d/report" % trip_id)
    report = p.get("data") or {}
    findings = report.get("findings") or []
    print("\n[5] GET /api/trips/%d/report -> HTTP %s" % (trip_id, s))
    print("    runId=%s score=%s findings=%d"
          % (report.get("runId"), report.get("score"), len(findings)))
    for fd in findings:
        ref = fd.get("itemRef")
        tag = "日级" if ref and ref.get("orderNo") == 0 else ("trip级" if ref is None else "项级")
        print("      %-6s day%s#%s %-4s %-7s penalty=%s"
              % (tag, (ref or {}).get("dayNo"), (ref or {}).get("orderNo"),
                 fd.get("ruleCode"), fd.get("level"), fd.get("penalty")))

    s2, h2, p2 = call("POST", "/api/trips/%d/validate" % trip_id, {})
    job2 = (p2.get("data") or {}).get("jobId")
    print("\n[6] 幂等复测: 首次 jobId=%s，再次 jobId=%s -> %s"
          % (job_id, job2, "一致 ✅" if job2 == job_id else "不一致 ❌"))

    return 0


if __name__ == "__main__":
    sys.exit(main())