import contextlib
import io
import unittest
from unittest.mock import patch

import cleanup_e2e


def _route(routes, default=None):
    """按 (method, path) 返回伪造响应，未命中的请求用 default。"""
    def fake_call(method, path, body=None, token=None):
        return routes.get((method, path), default or (200, {"data": {}}))
    return fake_call


LOGIN = ("POST", "/auth/login")
BANNERS = ("GET", "/admin/banners?page=1&size=100")
RECS = ("GET", "/admin/recommendations?page=1&size=100")
TEMPLATES = ("GET", "/admin/blind-box/templates?page=1&limit=100")


class CleanupE2ETest(unittest.TestCase):
    def test_all_requests_ok_prints_pass_and_exits_zero(self):
        routes = {
            LOGIN: (200, {"data": {"accessToken": "token"}}),
            BANNERS: (200, {"data": {"records": [{"id": 1, "title": "E2E banner"}]}}),
            ("DELETE", "/admin/banners/1"): (200, {}),
            RECS: (200, {"data": {"records": [{"id": 2, "title": "E2E rec"}]}}),
            ("DELETE", "/admin/recommendations/2"): (200, {}),
            TEMPLATES: (200, {"data": {"records": [
                {"id": 7, "name": "E2E 模板"},
                {"id": 8, "name": "P3合规盲盒 有订单"},
            ]}}),
            ("DELETE", "/admin/blind-box/templates/7"): (200, {}),
            ("DELETE", "/admin/blind-box/templates/8"): (409, {"error": "模板下有订单"}),
            ("PUT", "/admin/blind-box/templates/8"): (200, {"data": {"status": "INACTIVE"}}),
        }
        out, err = io.StringIO(), io.StringIO()
        with (
            patch.object(cleanup_e2e, "call", side_effect=_route(routes)),
            contextlib.redirect_stdout(out),
            contextlib.redirect_stderr(err),
        ):
            code = cleanup_e2e.main()

        self.assertEqual(code, 0, err.getvalue())
        self.assertIn("CLEANUP PASS", out.getvalue())
        self.assertIn("deleted=1", out.getvalue())
        self.assertIn("deactivated=1", out.getvalue())
        self.assertEqual(err.getvalue(), "")

    def test_failed_deactivation_is_reported_and_exit_nonzero(self):
        routes = {
            LOGIN: (200, {"data": {"accessToken": "token"}}),
            BANNERS: (200, {"data": {"records": []}}),
            RECS: (200, {"data": {"records": []}}),
            TEMPLATES: (200, {"data": {"records": [{"id": 7, "name": "E2E 模板"}]}}),
            ("DELETE", "/admin/blind-box/templates/7"): (409, {}),
            ("PUT", "/admin/blind-box/templates/7"): (500, {"error": "内部错误"}),
        }
        out, err = io.StringIO(), io.StringIO()
        with (
            patch.object(cleanup_e2e, "call", side_effect=_route(routes)),
            contextlib.redirect_stdout(out),
            contextlib.redirect_stderr(err),
        ):
            code = cleanup_e2e.main()

        self.assertEqual(code, 1)
        self.assertNotIn("CLEANUP PASS", out.getvalue())
        self.assertIn("CLEANUP FAIL", err.getvalue())
        self.assertIn("停用模板 7: HTTP 500 内部错误", err.getvalue())

    def test_failed_banner_delete_is_reported_and_exit_nonzero(self):
        routes = {
            LOGIN: (200, {"data": {"accessToken": "token"}}),
            BANNERS: (200, {"data": {"records": [{"id": 1, "title": "E2E banner"}]}}),
            ("DELETE", "/admin/banners/1"): (500, {"error": "服务异常"}),
            RECS: (200, {"data": {"records": []}}),
            TEMPLATES: (200, {"data": {"records": []}}),
        }
        out, err = io.StringIO(), io.StringIO()
        with (
            patch.object(cleanup_e2e, "call", side_effect=_route(routes)),
            contextlib.redirect_stdout(out),
            contextlib.redirect_stderr(err),
        ):
            code = cleanup_e2e.main()

        self.assertEqual(code, 1)
        self.assertNotIn("CLEANUP PASS", out.getvalue())
        self.assertIn("删除轮播图 1: HTTP 500 服务异常", err.getvalue())

    def test_login_failure_stops_before_any_cleanup(self):
        out, err = io.StringIO(), io.StringIO()
        with (
            patch.object(cleanup_e2e, "call", return_value=(401, {"error": "认证失败"})),
            contextlib.redirect_stdout(out),
            contextlib.redirect_stderr(err),
        ):
            code = cleanup_e2e.main()

        self.assertEqual(code, 1)
        self.assertNotIn("CLEANUP PASS", out.getvalue())
        self.assertIn("管理员登录失败", err.getvalue())

    def test_listing_failure_is_reported(self):
        routes = {
            LOGIN: (200, {"data": {"accessToken": "token"}}),
            BANNERS: (500, {"error": "查询失败"}),
            RECS: (200, {"data": {"records": []}}),
            TEMPLATES: (200, {"data": {"records": []}}),
        }
        out, err = io.StringIO(), io.StringIO()
        with (
            patch.object(cleanup_e2e, "call", side_effect=_route(routes)),
            contextlib.redirect_stdout(out),
            contextlib.redirect_stderr(err),
        ):
            code = cleanup_e2e.main()

        self.assertEqual(code, 1)
        self.assertIn("列出门户轮播图: HTTP 500 查询失败", err.getvalue())


if __name__ == "__main__":
    unittest.main()
