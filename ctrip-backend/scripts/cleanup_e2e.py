#!/usr/bin/env python3
"""非破坏性清理 E2E 产生的运营内容。

- 删除标题以 E2E 开头的轮播图/推荐位；
- 删除无订单的 E2E/P3/压测/秒杀模板；有订单的模板改为 INACTIVE；
- 不删除用户、订单、抽取记录（保留审计数据）。

每个清理请求都核对响应码：任何一项失败都会在 stderr 列出，并以非零退出码结束，
不会打印 CLEANUP PASS。

运行：
    python -I ctrip-backend/scripts/cleanup_e2e.py
"""

import json
import os
import sys
import urllib.error
import urllib.request

BASE = os.environ.get("BASE_URL", "http://localhost:8080/api/v1")
PREFIXES = ("E2E", "P3合规盲盒", "压测限定盲盒", "秒杀盲盒")


def call(method, path, body=None, token=None):
    req = urllib.request.Request(
        BASE + path,
        data=json.dumps(body).encode() if body is not None else None,
        method=method,
        headers={"Content-Type": "application/json",
                 **({"Authorization": "Bearer " + token} if token else {})})
    try:
        with urllib.request.urlopen(req, timeout=40) as response:
            return response.status, json.loads(response.read().decode() or "{}")
    except urllib.error.HTTPError as exc:
        return exc.code, json.loads(exc.read().decode() or "{}")


def _records(payload):
    data = payload.get("data") if isinstance(payload, dict) else None
    records = data.get("records") if isinstance(data, dict) else None
    return records if isinstance(records, list) else []


def main():
    failures = []

    def expect(method, path, body=None, token=None, what=""):
        """发出请求，非 200 记为失败并返回 (code, payload)。"""
        code, payload = call(method, path, body, token)
        if code != 200:
            detail = payload.get("error") if isinstance(payload, dict) else None
            failures.append(f"{what}: HTTP {code}" + (f" {detail}" if detail else ""))
        return code, payload

    code, payload = call("POST", "/auth/login", {
        "credential": "admin@example.com", "password": "Admin12345"})
    token = ((payload.get("data") or {}).get("accessToken")
             if isinstance(payload, dict) else None)
    if code != 200 or not token:
        print(f"CLEANUP FAIL: 管理员登录失败（HTTP {code}），未执行任何清理",
              file=sys.stderr)
        return 1

    deleted_banners = 0
    code, payload = expect("GET", "/admin/banners?page=1&size=100",
                           token=token, what="列出门户轮播图")
    if code == 200:
        for item in _records(payload):
            if str(item.get("title", "")).startswith("E2E"):
                code, _ = expect("DELETE", f"/admin/banners/{item['id']}",
                                 token=token, what=f"删除轮播图 {item['id']}")
                if code == 200:
                    deleted_banners += 1

    deleted_recs = 0
    code, payload = expect("GET", "/admin/recommendations?page=1&size=100",
                           token=token, what="列出推荐位")
    if code == 200:
        for item in _records(payload):
            if str(item.get("title", "")).startswith("E2E"):
                code, _ = expect("DELETE", f"/admin/recommendations/{item['id']}",
                                 token=token, what=f"删除推荐位 {item['id']}")
                if code == 200:
                    deleted_recs += 1

    deleted_templates = 0
    deactivated_templates = 0
    code, payload = expect("GET", "/admin/blind-box/templates?page=1&limit=100",
                           token=token, what="列出盲盒模板")
    if code == 200:
        for item in _records(payload):
            if not str(item.get("name", "")).startswith(PREFIXES):
                continue
            # 有订单的模板删除会失败（业务上不允许），这是预期的降级路径：
            # 先尝试删除，失败则改为停用，两步都核对响应码。
            code, _ = call("DELETE", f"/admin/blind-box/templates/{item['id']}",
                           token=token)
            if code == 200:
                deleted_templates += 1
                continue
            code, _ = expect("PUT", f"/admin/blind-box/templates/{item['id']}",
                             {"status": "INACTIVE"}, token=token,
                             what=f"停用模板 {item['id']}")
            if code == 200:
                deactivated_templates += 1

    print(f"banners deleted={deleted_banners}, recommendations deleted={deleted_recs}")
    print(f"templates deleted={deleted_templates}, deactivated={deactivated_templates}")

    if failures:
        for failure in failures:
            print(f"CLEANUP FAIL: {failure}", file=sys.stderr)
        print(f"CLEANUP FAIL: {len(failures)} 个清理请求未成功", file=sys.stderr)
        return 1

    print("CLEANUP PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
