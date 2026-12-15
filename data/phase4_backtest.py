#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""B-4.6 样本回测脚本（PR #37 返修版；纯标准库，CI 可跑，无需 Key/网络/数据库）。

三块能力（对应返修清单）：
  P0-1  显式消费 data/labeled_samples.json 的 36 条标注样本，按证据复算规则 level，
        输出混淆矩阵草稿（TP/FP/TN/FN、Precision/Recall/F1/Accuracy，按规则/场景分组），
        落盘 data/confusion_matrix_draft.json，确定可重复；预留 Wilson 95% 区间替换点。
        与 6 条修正轨迹样本合计 42 条（30–50 区间）。
  P0-2  参考模型只自动接受 MVP 四动作；非 MVP 动作仅建议（accepted=false），不改变状态。
  P0-3  tripRules 仅 R4.1；R4.2 按 (rule, day) 计数，同日第 3 条起 capped 不扣。
  P0-4  items/findings 按契约结构消费（amapPoiId/poiName/lng/lat/...；itemRef/ruleVersion/penalty/capped）。
  P1-1  候选开放覆盖校验：用本地 CSV 核对每个候选在演示日（周六=6/周日=7）有开放时段行。
  P1-3  expected 逐轮轨迹断言（before/after/accepted/reason）。

用法： python data/phase4_backtest.py
退出码：0=全部通过；1=存在断言失败
输出：逐项 PASS/FAIL + 轨迹表 + 混淆矩阵草稿（脱敏，无 Key 信息）
"""

from __future__ import annotations

import csv
import hashlib
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
D = ROOT / "data"

PASS, FAIL = "PASS", "FAIL"
COUNTED = {"WARN", "FAIL"}
DEFAULT_ITEM_KEYS = ["dayNo", "orderNo", "amapPoiId", "requestedStartTime", "transportMode"]
# 阈值口径来自详设 §3 与阶段三标注样本 evidence
R1_1_THRESHOLD = 0.6
R2_1_THRESHOLD_MIN = 10


def load(name):
    return json.loads((D / name).read_text(encoding="utf-8"))


def load_open_periods():
    """poiKey -> {weekday: (open, close)}，仅本地 CSV，不联网。"""
    m = {}
    for name in ("poi_open_period_v3.csv", "poi_open_period_15点.csv"):
        with (D / name).open(encoding="utf-8-sig", newline="") as f:
            for r in csv.DictReader(f):
                m.setdefault(r["poi_key"], {})[int(r["weekday"])] = (
                    r["open_time"], r["close_time"])
    return m


def load_poi_keys():
    with (D / "poi_knowledge_25条.csv").open(encoding="utf-8-sig", newline="") as f:
        return {r["amap_poi_id"]: r["poi_key"] for r in csv.DictReader(f)}


def load_tag_policy():
    """B-4.6 补修：读 tag_mapping.json 的 poiTags / categoryTags（来源与生产 TagMapping 一致）。"""
    m = load("tag_mapping.json")
    return m.get("poiTags", {}), m.get("categoryTags", {})


def expected_tags(poi_id, cat, poi_tags, category_tags):
    """poiTags 非空取 poiTags，否则 categoryRuleKey→categoryTags，皆空 []。"""
    by_poi = poi_tags.get(poi_id)
    if by_poi:
        return list(by_poi)
    by_cat = category_tags.get(cat)
    if by_cat:
        return list(by_cat)
    return []


# ------------------------------------------------------------------ 参考模型（与 gen / Java 独立实现）
def metrics(findings, penalty, trip_rules):
    fail = weighted = capped = 0
    counts = {}
    for fd in findings:
        rule, level = fd["ruleCode"], fd["level"]
        if level not in COUNTED:
            continue
        ref = fd.get("itemRef") or {}
        day = ref.get("dayNo", 0)
        p = fd.get("penalty", penalty.get(rule, 0))
        weighted += p
        if level == "FAIL":
            fail += 1
        key = (rule, "TRIP") if rule in trip_rules else (rule, day)
        counts[key] = counts.get(key, 0) + 1
        cap = 1 if rule in trip_rules else 2
        if counts[key] <= cap:
            capped += p
    return {"failCount": fail, "weightedPenalty": weighted, "cappedPenalty": capped,
            "score": max(0, min(100, round(100 - capped)))}


def state_hash(items, keys):
    ordered = sorted(items, key=lambda x: (x["dayNo"], x["orderNo"]))
    parts = [json.dumps({k: it.get(k) for k in keys},
                        ensure_ascii=False, separators=(",", ":")) for it in ordered]
    return hashlib.sha256(("[" + ",".join(parts) + "]").encode("utf-8")).hexdigest()


def better(before, after):
    ka = (before["failCount"], before["weightedPenalty"], -before["score"])
    kb = (after["failCount"], after["weightedPenalty"], -after["score"])
    return kb < ka


def replay(sample, penalty, trip_rules, max_iter, auto_actions, hash_keys):
    cur_items = sample["baseline"]["items"]
    cur_fds = sample["baseline"]["findings"]
    cur = metrics(cur_fds, penalty, trip_rules)
    baseline = dict(cur)
    seen = {state_hash(cur_items, hash_keys)}
    status = reason = None
    iterations = 0
    trace = []

    for step in sample["iterations"]:
        iterations = step["iteration"]
        code = step["actionCode"]
        new_items, new_fds = step["itemsAfter"], step["findingsAfter"]
        new = metrics(new_fds, penalty, trip_rules)
        h = state_hash(new_items, hash_keys)
        row = {
            "iteration": iterations, "actionCode": code, "targetItem": step.get("targetItem"),
            "failCountBefore": cur["failCount"], "failCountAfter": new["failCount"],
            "weightedPenaltyBefore": cur["weightedPenalty"],
            "weightedPenaltyAfter": new["weightedPenalty"],
            "scoreBefore": cur["score"], "scoreAfter": new["score"],
            "accepted": False, "reason": "",
        }
        if code not in auto_actions:
            row["reason"] = "非 MVP 动作仅生成建议，不进入自动迭代"
            trace.append(row)
            continue
        if h in seen:
            status, reason = "NOT_CONVERGED", "REPEATED_STATE"
            row["reason"] = "重复 stateHash，回滚并停止"
            trace.append(row)
            break
        if not better(cur, new):
            row["reason"] = "字典序未严格改善，回滚"
            trace.append(row)
            continue
        cur_items, cur_fds, cur = new_items, new_fds, new
        seen.add(h)
        row["accepted"] = True
        row["reason"] = code
        trace.append(row)
        if cur["failCount"] == 0:
            status, reason = "CONVERGED", "failCount=0"
            break
    if status is None:
        if cur["failCount"] == 0:
            status, reason = "CONVERGED", "failCount=0"
        else:
            status, reason = "NOT_CONVERGED", "MAX_ITERATIONS"
    return {"status": status, "reason": reason, "iterations": iterations,
            "finalScore": cur["score"], "baseline": baseline, "trace": trace}


# ------------------------------------------------------------------ P0-1 混淆矩阵：规则 level 复算
def predict_level(rule, ev):
    """从 evidence facts 按规则口径复算 level（不读标注 level）。"""
    if ev.get("unknownReason"):
        return "UNKNOWN"
    if rule == "R1.1":
        if ev.get("matchSource") == "ALIAS":
            return "PASS"
        sim = ev.get("similarity")
        th = ev.get("threshold", R1_1_THRESHOLD)
        return "PASS" if isinstance(sim, (int, float)) and sim >= th else "FAIL"
    if rule == "R1.2":
        return "PASS" if ev.get("candidateCity") == ev.get("tripCity") else "WARN"
    if rule == "R2.1":
        if ev.get("declaredCommuteMin") is None or ev.get("reason") == "NO_DECLARATION":
            return "NA"
        delta, th = ev.get("deltaMin"), ev.get("thresholdMin", R2_1_THRESHOLD_MIN)
        return "WARN" if isinstance(delta, (int, float)) and delta > th else "PASS"
    if rule == "R2.2":
        if ev.get("reason") == "NO_REQUEST" or ev.get("requestedStartTime") is None:
            return "NA"
        req, earliest = ev.get("requestedStartTime"), ev.get("earliestStartTime")
        if not req or not earliest:
            return "UNKNOWN"
        return "PASS" if req >= earliest else "FAIL"
    return "UNKNOWN"


def to_binary(level):
    """违规=1（FAIL/WARN）；正常=0（PASS）；UNKNOWN/NA=None（不进矩阵）。"""
    if level in ("FAIL", "WARN"):
        return 1
    if level == "PASS":
        return 0
    return None


def confusion_entry(tp, fp, tn, fn):
    prec = tp / (tp + fp) if tp + fp else 0.0
    rec = tp / (tp + fn) if tp + fn else 0.0
    f1 = 2 * prec * rec / (prec + rec) if prec + rec else 0.0
    total = tp + fp + tn + fn
    return {
        "TP": tp, "FP": fp, "TN": tn, "FN": fn,
        "precision": round(prec, 4), "recall": round(rec, 4),
        "f1": round(f1, 4), "accuracy": round((tp + tn) / total, 4) if total else 0.0,
        "n": total,
    }


def build_confusion(labeled):
    buckets = {}       # key -> [(truth, pred)]
    excluded = 0
    for case in labeled["cases"]:
        for fd in case["expected"]:
            rule = fd["ruleCode"]
            truth = to_binary(fd["level"])
            pred = to_binary(predict_level(rule, fd.get("evidence", {})))
            scenario = ("违规" if fd["level"] in ("FAIL", "WARN")
                        else "正常" if fd["level"] == "PASS" else "不可判定")
            for key in ("ALL", "rule:" + rule, "scenario:" + scenario):
                buckets.setdefault(key, []).append((truth, pred))
            if truth is None or pred is None:
                excluded += 1
    out = {}
    for key, pairs in buckets.items():
        valid = [(t, p) for t, p in pairs if t is not None and p is not None]
        tp = sum(1 for t, p in valid if t == 1 and p == 1)
        fp = sum(1 for t, p in valid if t == 0 and p == 1)
        tn = sum(1 for t, p in valid if t == 0 and p == 0)
        fn = sum(1 for t, p in valid if t == 1 and p == 0)
        out[key] = confusion_entry(tp, fp, tn, fn)
    return out, excluded


# ------------------------------------------------------------------ 校验
def check_candidates(data, open_periods, poi_keys, poi_tags, category_tags):
    errs = []
    meta = data["_meta"]
    targets = data["targets"]
    if len(targets) != meta["total"]["targets"]:
        errs.append("target 数量与 _meta 不一致")
    for t in targets:
        tg, cands = t["target"], t["candidates"]
        if len(cands) != 2:
            errs.append(f"{tg['poiName']}: 候选数={len(cands)} != 2")
        for c in cands:
            name = c["name"]
            if not c.get("poiKey"):
                errs.append(f"{name}: 缺 poiKey")
            elif c["poiKey"] not in open_periods:
                errs.append(f"{name}: poiKey={c['poiKey']} 无开放时段数据")
            else:
                # P1-1：演示日周六(6)/周日(7) 必须都有开放时段行（不联网、不连 DB）
                for wd in (6, 7):
                    if wd not in open_periods[c["poiKey"]]:
                        errs.append(f"{name}: 演示日 weekday={wd} 无开放时段行")
            expected_key = poi_keys.get(c["amapPoiId"])
            if expected_key and c.get("poiKey") != expected_key:
                errs.append(f"{name}: poiKey 与 CSV 不一致（{c.get('poiKey')} != {expected_key}）")
            if c["categoryRuleKey"] != tg["categoryRuleKey"]:
                errs.append(f"{tg['poiName']}→{name}: 类别不一致")
            if c["city"] != "广州":
                errs.append(f"{name}: 非同城")
            if not (c["lng"] and c["lat"]):
                errs.append(f"{name}: 缺坐标")
            if c["verify"]["r11"] != "PASS" or c["verify"]["r12"] != "PASS":
                errs.append(f"{name}: 验证口径非 PASS")
            # B-4.6 补修：tags 必须为字符串数组、按 tag_mapping 策略核对、非 fixed 非空
            tg_tags = c.get("tags")
            if not isinstance(tg_tags, list) or not all(isinstance(x, str) for x in tg_tags):
                errs.append(f"{name}: tags 非字符串数组")
            else:
                want = expected_tags(c["amapPoiId"], c["categoryRuleKey"],
                                     poi_tags, category_tags)
                if tg_tags != want:
                    errs.append(f"{name}: tags 与 tag_mapping 策略不一致（{tg_tags} != {want}）")
                if t["eligibility"]["replaceable"] and not tg_tags:
                    errs.append(f"{name}: 自动可替换候选 tags 不可为空")
        if tg["fixedBooking"] and t["eligibility"]["replaceable"]:
            errs.append(f"{tg['poiName']}: fixedBooking 不应可自动替换")
    return not errs, errs


def check_contract(samples):
    """P0-4：items/findings 必须是契约结构。"""
    errs = []
    item_req = {"dayNo", "orderNo", "amapPoiId", "poiName", "fixedBooking", "mustVisit"}
    finding_req = {"itemRef", "ruleCode", "ruleVersion", "level", "evidence", "penalty", "capped"}
    for s in samples["samples"]:
        if not s.get("trip", {}).get("days") or not s.get("trip", {}).get("origin"):
            errs.append(f"{s['caseId']}: trip 缺 days/origin")
        groups = [("baseline", s["baseline"]["items"], s["baseline"]["findings"])]
        for step in s["iterations"]:
            groups.append((f"iter{step['iteration']}", step["itemsAfter"], step["findingsAfter"]))
        for label, items, fds in groups:
            for it in items:
                miss = item_req - it.keys()
                if miss:
                    errs.append(f"{s['caseId']}/{label}: item 缺字段 {sorted(miss)}")
            for fd in fds:
                miss = finding_req - fd.keys()
                if miss:
                    errs.append(f"{s['caseId']}/{label}: finding 缺字段 {sorted(miss)}")
    return not errs, errs


def main():
    ok = True
    cands = load("replacement_candidates.json")
    samples = load("repair_samples.json")
    labeled = load("labeled_samples.json")
    open_periods = load_open_periods()
    poi_keys = load_poi_keys()
    poi_tags, category_tags = load_tag_policy()

    meta = samples["_meta"]
    penalty = meta["penaltyTable"]
    trip_rules = set(meta["tripRules"])
    max_iter = meta["maxIterations"]
    auto_actions = set(meta["autoExecutableActions"])
    hash_keys = meta["rules"].get("stateHashKeys", DEFAULT_ITEM_KEYS)

    print("=== B-4.6 替换候选校验（P1-1 开放覆盖 + 补修 tags） ===")
    c_ok, c_errs = check_candidates(cands, open_periods, poi_keys, poi_tags, category_tags)
    print(f"  targets={cands['_meta']['total']['targets']} "
          f"candidates={cands['_meta']['total']['candidates']}  [{PASS if c_ok else FAIL}]")
    for e in c_errs:
        ok = False
        print("    -", e)

    print("=== B-4.6 样本契约结构校验（P0-4） ===")
    s_ok, s_errs = check_contract(samples)
    print(f"  repair_samples={len(samples['samples'])}  [{PASS if s_ok else FAIL}]")
    for e in s_errs:
        ok = False
        print("    -", e)

    print("=== B-4.6 修正轨迹 replay + 逐轮断言（P0-2/P0-3/P1-3） ===")
    for s in samples["samples"]:
        got = replay(s, penalty, trip_rules, max_iter, auto_actions, hash_keys)
        exp = s["expected"]
        mismatches = []
        for k in ("status", "reason", "iterations", "finalScore"):
            if k in exp and got[k] != exp[k]:
                mismatches.append(f"{k}: expected={exp[k]} actual={got[k]}")
        if exp.get("baseline") != got["baseline"]:
            mismatches.append(f"baseline: expected={exp.get('baseline')} actual={got['baseline']}")
        # P1-3：逐轮轨迹断言（契约 RepairTraceEntry 字段）
        trace_keys = ("iteration", "actionCode", "targetItem", "failCountBefore",
                      "failCountAfter", "weightedPenaltyBefore", "weightedPenaltyAfter",
                      "scoreBefore", "scoreAfter", "accepted", "reason")
        ex_trace, got_trace = exp.get("trace", []), got["trace"]
        if len(ex_trace) != len(got_trace):
            mismatches.append(f"trace len: expected={len(ex_trace)} actual={len(got_trace)}")
        else:
            for i, (e, g) in enumerate(zip(ex_trace, got_trace)):
                for k in trace_keys:
                    if e.get(k) != g.get(k):
                        mismatches.append(f"trace[{i}].{k}: expected={e.get(k)} actual={g.get(k)}")
        if mismatches:
            ok = False
        print(f"  [{PASS if not mismatches else FAIL}] {s['caseId']} {s['name']}")
        for m in mismatches:
            print("    -", m)
        # 轨迹表（hash8 用每轮 itemsAfter 实算，不落盘）
        print(f"    {'iter':>5} {'hash8':>10} {'fail':>5} {'wp':>4} {'score':>5} {'acc':>5}  reason")
        for t in got_trace:
            src_items = (s["baseline"]["items"] if t["iteration"] == 0 else
                         s["iterations"][t["iteration"] - 1]["itemsAfter"])
            h = state_hash(src_items, hash_keys)
            print(f"    {t['iteration']:>5} {h[:8]:>10} "
                  f"{t['failCountAfter']:>5} {t['weightedPenaltyAfter']:>4} "
                  f"{t['scoreAfter']:>5} {str(t['accepted']):>5}  {t['reason']}")

    print("=== B-4.6 混淆矩阵草稿（P0-1：复用阶段三标注样本） ===")
    matrix, excluded = build_confusion(labeled)
    draft = {
        "_meta": {
            "purpose": "B-4.6 回测混淆矩阵草稿（阶段六替换为 Wilson 95% 区间）",
            "built_by": "B（陈俊铭）", "built_at": CHECKED_DATE,
            "sources": ["data/labeled_samples.json（36 条阶段三标注样本）",
                        "data/repair_samples.json（6 条修正轨迹样本，另做 replay 断言）"],
            "total_samples": len(labeled["cases"]) + len(samples["samples"]),
            "classified_samples": len(labeled["cases"]),
            "excluded_from_matrix": excluded,
            "binary": "positive=FAIL/WARN（需修正）；negative=PASS；UNKNOWN/NA 不计入矩阵",
            "wilson_placeholder": "阶段六：对 precision/recall/f1 用 Wilson 95% 区间替换点估计；"
                                  "本轮仅草稿，字段名 precision/recall/f1 保持不变，追加 *_wilson95 字段即可",
        },
        "groups": matrix,
    }
    (D / "confusion_matrix_draft.json").write_text(
        json.dumps(draft, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    for key in sorted(matrix, key=lambda k: (k != "ALL", k)):
        m = matrix[key]
        print(f"  [{key}] TP={m['TP']} FP={m['FP']} TN={m['TN']} FN={m['FN']} "
              f"P={m['precision']} R={m['recall']} F1={m['f1']} Acc={m['accuracy']}")
    total = draft["_meta"]["total_samples"]
    print(f"  样本总数={total}（30–50 区间）")
    if not (30 <= total <= 50):
        ok = False
        print("    - 样本总数不在 30–50 区间")
    print("  落盘: data/confusion_matrix_draft.json")

    print("=== 汇总 ===")
    print(f"  结论: {PASS if ok else FAIL}")
    return 0 if ok else 1


CHECKED_DATE = "2026-12-14"


if __name__ == "__main__":
    sys.exit(main())
