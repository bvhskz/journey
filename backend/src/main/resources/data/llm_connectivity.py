#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
T1.11 大模型 Key 连通性验证脚本（偏好解析最小调用一次）
验证：偏好文本 -> pace/budget/tags 结构化输出；超时 30s；失败退模板。

用法（组里定的是 DeepSeek，默认值已配好，只需填 Key）：
  export LLM_API_KEY="你的Key"
  python integration/llm_connectivity.py

若要临时测别家服务，覆盖下面两个环境变量即可：
  export LLM_BASE_URL="https://api.deepseek.com"
  export LLM_MODEL="deepseek-flash"

Windows PowerShell:
  $env:LLM_API_KEY="你的Key"; python integration/llm_connectivity.py

依赖：仅 Python 标准库。
配置口径：详设工作底稿 §基线 external.llm.timeout-seconds=30, fallback-template=true
输出口径：M1 偏好解析 POST /api/trips/{id}/preferences/parse —— 仅输出 pace/budget/tags，用户确认。
"""

import json
import os
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime

API_KEY = os.environ.get("LLM_API_KEY", "").strip()
BASE_URL = os.environ.get("LLM_BASE_URL", "https://api.deepseek.com").strip().rstrip("/")
MODEL = os.environ.get("LLM_MODEL", "deepseek-flash").strip()
TIMEOUT = 30  # 秒，与 external.llm.timeout-seconds 一致

SAMPLE_INPUT = "想周末去广州玩两天，轻松点别太赶，预算大概每人500到800，喜欢博物馆和老街区，不吃辣。"

SYSTEM_PROMPT = (
    "你是行程偏好解析器。把用户的中文偏好解析成 JSON，只输出 pace/budget/tags 三个字段，不要输出其它文字。"
    "pace 取 relaxed|normal|tight；budget 是对象含 min/max 两个整数（人民币元/人）；"
    "tags 是字符串数组，最多5个，从 museum/history/food/nature/nightlife/shopping/photography 中选。"
)

# 失败退模板：按配置 fallback-template=true，保证不可用时有确定输出
FALLBACK = {"pace": "normal", "budget": {"min": 0, "max": 5000}, "tags": [], "source": "fallback_template"}


def call_llm():
    url = BASE_URL + "/chat/completions"
    payload = {
        "model": MODEL,
        "messages": [
            {"role": "system", "content": SYSTEM_PROMPT},
            {"role": "user", "content": SAMPLE_INPUT},
        ],
        "temperature": 0,
        "response_format": {"type": "json_object"},
    }
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers={
            "Authorization": f"Bearer {API_KEY}",
            "Content-Type": "application/json",
        },
        method="POST",
    )
    t0 = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=TIMEOUT) as resp:
            body = json.loads(resp.read().decode("utf-8"))
            cost = (time.perf_counter() - t0) * 1000
            content = body["choices"][0]["message"]["content"]
            usage = body.get("usage", {})
            return content, round(cost, 1), usage, None
    except Exception as e:  # noqa: BLE001
        cost = (time.perf_counter() - t0) * 1000
        return None, round(cost, 1), {}, f"{type(e).__name__}: {e}"


def main():
    if not API_KEY:
        print("ERROR: 请先设置环境变量 LLM_API_KEY")
        sys.exit(2)
    print(f"开始时间: {datetime.now().isoformat(timespec='seconds')}")
    print(f"端点: {BASE_URL}  模型: {MODEL}  超时={TIMEOUT}s  Key前缀: {API_KEY[:6]}...")

    content, cost, usage, err = call_llm()
    result = {"checked_at": datetime.now().isoformat(timespec="seconds"),
              "endpoint": BASE_URL, "model": MODEL, "timeout_seconds": TIMEOUT,
              "sample_input": SAMPLE_INPUT, "latency_ms": cost, "usage": usage}

    if err:
        print(f"\n调用失败: {err}（耗时 {cost}ms）")
        print(f"按 fallback-template=true 退模板: {json.dumps(FALLBACK, ensure_ascii=False)}")
        result.update({"pass": False, "error": err, "fallback": FALLBACK})
        status = 1
    else:
        print(f"\n调用成功（耗时 {cost}ms）")
        print(f"原始输出: {content}")
        print(f"token 用量: {usage}")
        try:
            parsed = json.loads(content)
            # 只保留契约字段 pace/budget/tags
            clean = {k: parsed.get(k) for k in ("pace", "budget", "tags")}
            print(f"解析结果: {json.dumps(clean, ensure_ascii=False)}")
            result.update({"pass": True, "parsed": clean})
            status = 0
        except json.JSONDecodeError as je:
            print(f"JSON 解析失败（{je}），退模板: {json.dumps(FALLBACK, ensure_ascii=False)}")
            result.update({"pass": False, "error": f"JSONDecodeError: {je}", "fallback": FALLBACK,
                           "raw_content": content})
            status = 1

    out_path = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                            "llm_connectivity_result.json")
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False, indent=2)
    print(f"\n结果已写入: {out_path}")
    print(f"结论: {'PASS' if status == 0 else 'FAIL（已退模板）'}")
    sys.exit(status)


if __name__ == "__main__":
    main()
