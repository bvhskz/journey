#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""B-4.6 样本回测脚本（纯标准库，CI 可跑，无需 Key/网络/数据库）。

以详设 §3、§8 + A-4.1 契约 v4 的参考模型，replay data/repair_samples.json：
  - cappedPenalty：同规则同日≤2、trip 级≤1、仅 WARN/FAIL 计分（UNKNOWN/NA/PASS 不计）
  - score=round(clamp(100−Σcapped,0,100))；weightedPenalty=Σ WARN/FAIL penalty（不封顶）
  - 接受字典序：(failCount, weightedPenalty, -score) 严格变小才接受，否则回滚
  - stateHash=sha256(规范 JSON(items 按 dayNo/orderNo 排序，键序固定、无空格、UTF-8))
  - 护栏：stateHash 命中历史→回滚并 NOT_CONVERGED(REPEATED_STATE)；>3 轮仍 fail→NOT_CONVERGED(MAX_ITERATIONS)
同时校验 data/replacement_candidates.json 的结构与候选约束。

用法： python data/phase4_backtest.py
退出码：0=全部通过；1=存在断言失败
输出：逐项 PASS/FAIL + 轨迹表（脱敏，无 Key 信息）
"""

from __future__ import annotations

import hashlib
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
D = ROOT / "data"

PASS, FAIL = "PASS", "FAIL"
COUNTED_LEVELS = {"WARN", "FAIL"}
ITEM_KEYS = ["dayNo", "orderNo", "poiId", "requestedStartTime", "transportMode"]


def load(name):
    return json.loads((D / name).read_text(encoding="utf-8"))


# ------------------------------------------------------------------ 参考模型
def metrics(findings, penalty, trip_rules):
    """由 findings 实算 failCount / cappedPenalty / weightedPenalty / score。"""
    fail_count = 0
    weighted = 0
    counts = {}  # (ruleCode, dayNo 或 'TRIP') -> 计数
    capped = 0
    for fd in findings:
        rule, level, day = fd["ruleCode"], fd["level"], fd.get("dayNo", 0)
        if level not in COUNTED_LEVELS:
            continue
        p = penalty.get(rule, 0)
        weighted += p
        if level == "FAIL":
            fail_count += 1
        key = (rule, "TRIP") if rule in trip_rules else (rule, day)
        counts[key] = counts.get(key, 0) + 1
        cap = 1 if rule in trip_rules else 2
        if counts[key] <= cap:
            capped += p
    score = max(0, min(100, round(100 - capped)))
    return {
        "failCount": fail_count,
        "weightedPenalty": weighted,
        "cappedPenalty": capped,
        "score": score,
    }


def state_hash(items):
    """详设口径：规范 JSON（按键序固定、无空格、UTF-8）后 sha256。"""
    ordered = []
    for it in sorted(items, key=lambda x: (x["dayNo"], x["orderNo"])):
        obj = {}
        for k in ITEM_KEYS:  # 固定键序，保证跨 Python/Java 一致
            obj[k] = it.get(k)
        ordered.append(json.dumps(obj, ensure_ascii=False, separators=(",", ":")))
    canonical = "[" + ",".join(ordered) + "]"
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def better(before, after):
    """字典序严格变小才接受：(failCount, weightedPenalty, -score)。"""
    ka = (before["failCount"], before["weightedPenalty"], -before["score"])
    kb = (after["failCount"], after["weightedPenalty"], -after["score"])
    return kb < ka


def replay(sample, penalty, trip_rules, max_iter):
    """按参考模型 replay 单个样本，返回 (status, reason, iterations, finalScore, trace)。"""
    cur_items = sample["baseline"]["items"]
    cur_findings = sample["baseline"]["findings"]
    cur = metrics(cur_findings, penalty, trip_rules)
    seen = {state_hash(cur_items)}
    trace = [{
        "iteration": 0,
        "stateHash": state_hash(cur_items),
        "failCount": cur["failCount"],
        "weightedPenalty": cur["weightedPenalty"],
        "score": cur["score"],
        "accepted": None,
        "reason": "baseline",
    }]
    status, reason = None, None
    iterations = 0
    max_score = cur["score"]

    for step in sample["iterations"]:
        iterations = step["iteration"]
        new_items = step["itemsAfter"]
        new_findings = step["findingsAfter"]
        new_metrics = metrics(new_findings, penalty, trip_rules)
        h = state_hash(new_items)
        max_score = max(max_score, new_metrics["score"])

        if h in seen:
            status, reason = "NOT_CONVERGED", "REPEATED_STATE"
            trace.append({
                "iteration": iterations,
                "stateHash": h,
                "failCount": new_metrics["failCount"],
                "weightedPenalty": new_metrics["weightedPenalty"],
                "score": new_metrics["score"],
                "accepted": False,
                "reason": "重复 stateHash，回滚并停止",
            })
            break

        if not better(cur, new_metrics):
            trace.append({
                "iteration": iterations,
                "stateHash": h,
                "failCount": new_metrics["failCount"],
                "weightedPenalty": new_metrics["weightedPenalty"],
                "score": new_metrics["score"],
                "accepted": False,
                "reason": "字典序未严格改善，回滚",
            })
            continue  # 状态/findings 不变，不加入 seen

        # 接受
        cur_items, cur_findings, cur = new_items, new_findings, new_metrics
        seen.add(h)
        trace.append({
            "iteration": iterations,
            "stateHash": h,
            "failCount": cur["failCount"],
            "weightedPenalty": cur["weightedPenalty"],
            "score": cur["score"],
            "accepted": True,
            "reason": step["actionCode"],
        })
        if cur["failCount"] == 0:
            status, reason = "CONVERGED", "failCount=0"
            break

    if status is None:
        if cur["failCount"] == 0:
            status, reason = "CONVERGED", "failCount=0"
        else:
            status, reason = "NOT_CONVERGED", "MAX_ITERATIONS"
    return status, reason, iterations, max_score, trace


# ------------------------------------------------------------------ 校验
def check_candidates(data):
    """校验候选结构与约束，返回 (ok, 失败信息列表)。"""
    errs = []
    meta = data["_meta"]
    targets = data["targets"]
    if len(targets) != meta["total"]["targets"]:
        errs.append("target 数量与 _meta 不一致")
    for t in targets:
        tg = t["target"]
        cands = t["candidates"]
        if len(cands) != 2:
            errs.append(f"{tg['poiName']}: 候选数={len(cands)} != 2")
        for c in cands:
            if c["categoryRuleKey"] != tg["categoryRuleKey"]:
                errs.append(f"{tg['poiName']}→{c['name']}: 类别不一致")
            if c["city"] != "广州":
                errs.append(f"{c['name']}: 非同城")
            if not (c["lng"] and c["lat"]):
                errs.append(f"{c['name']}: 缺坐标")
            if c["verify"]["r11"] != "PASS" or c["verify"]["r12"] != "PASS":
                errs.append(f"{c['name']}: 验证口径非 PASS")
        if tg["fixedBooking"] and t["eligibility"]["replaceable"]:
            errs.append(f"{tg['poiName']}: fixedBooking 不应可自动替换")
    return not errs, errs


def main():
    ok = True
    cands = load("replacement_candidates.json")
    samples = load("repair_samples.json")
    meta = samples["_meta"]
    penalty = meta["penaltyTable"]
    trip_rules = set(meta["tripRules"])
    max_iter = meta["maxIterations"]

    print("=== B-4.6 替换候选校验 ===")
    c_ok, c_errs = check_candidates(cands)
    print(f"  targets={cands['_meta']['total']['targets']} "
          f"candidates={cands['_meta']['total']['candidates']}  "
          f"[{PASS if c_ok else FAIL}]")
    for e in c_errs:
        ok = False
        print("    -", e)

    print("=== B-4.6 回测样本 replay ===")
    for s in samples["samples"]:
        status, reason, iters, max_score, trace = replay(s, penalty, trip_rules, max_iter)
        exp = s["expected"]
        got = {"status": status, "iterations": iters}
        if "reason" in exp:
            got["reason"] = reason
        if "finalScore" in exp:
            got["finalScore"] = max_score
        passed = all(got.get(k) == v for k, v in exp.items())
        if not passed:
            ok = False
        print(f"  [{PASS if passed else FAIL}] {s['caseId']} {s['name']}")
        print(f"    expected={exp}")
        print(f"    actual  ={got}")
        print(f"    {'iter':>5} {'hash8':>10} {'fail':>5} {'wp':>4} {'score':>5} {'acc':>5}  reason")
        for t in trace:
            print(f"    {t['iteration']:>5} {t['stateHash'][:8]:>10} "
                  f"{t['failCount']:>5} {t['weightedPenalty']:>4} {t['score']:>5} "
                  f"{str(t['accepted']):>5}  {t['reason']}")

    print("=== 汇总 ===")
    print(f"  结论: {PASS if ok else FAIL}")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
