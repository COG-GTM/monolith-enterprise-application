import io
import json
from pathlib import Path
import runpy
import unittest
from unittest.mock import patch
from urllib.error import HTTPError


PROBE = runpy.run_path(Path(__file__).resolve().parents[1] / "verify-return-revision.py")
SERVICE_URL = "https://snowman-example-uc.a.run.app"
TAG_URL = "https://return-check---snowman-example-uc.a.run.app"
REVISION = "snowman-00001-example"
HEALTH = json.dumps({"status": "UP", "revision": REVISION}).encode()


class Response(io.BytesIO):
    status = 200


class ReturnVerificationTest(unittest.TestCase):
    @patch("urllib.request.build_opener")
    def test_checks_both_paths_through_the_tag_with_exact_revision(self, build_opener):
        opener = build_opener.return_value
        opener.open.side_effect = [
            Response(b"test-identity-token"),
            Response(HEALTH),
            Response(b'{"id":1,"version":"1.0"}'),
        ]

        PROBE["verify"](TAG_URL, SERVICE_URL, REVISION)

        metadata, health, app_info = [args[0] for args, _ in opener.open.call_args_list]
        self.assertIn("audience=https%3A%2F%2Fsnowman-example-uc.a.run.app", metadata.full_url)
        self.assertEqual(metadata.get_header("Metadata-flavor"), "Google")
        for request, path in ((health, "/health"), (app_info, "/app/info")):
            self.assertEqual(request.full_url, TAG_URL + path)
            self.assertEqual(request.get_method(), "GET")
            self.assertIsNone(request.data)
            self.assertEqual(request.get_header("X-serverless-authorization"), "Bearer test-identity-token")

    @patch("urllib.request.build_opener")
    def test_rejects_path_in_tag_url_before_sending_any_request(self, build_opener):
        with self.assertRaisesRegex(ValueError, "Expected an HTTPS run.app origin"):
            PROBE["verify"](TAG_URL + "/client/new", SERVICE_URL, REVISION)
        build_opener.assert_not_called()

    @patch("urllib.request.build_opener")
    def test_accepts_null_app_info_version(self, build_opener):
        build_opener.return_value.open.side_effect = [
            Response(b"test-identity-token"),
            Response(HEALTH),
            Response(b'{"id":1,"version":null}'),
        ]

        PROBE["verify"](TAG_URL, SERVICE_URL, REVISION)

    @patch("urllib.request.build_opener")
    def test_rejects_missing_or_non_string_non_null_app_info_version(self, build_opener):
        for info in (b'{"id":1}', b'{"id":1,"version":1}'):
            with self.subTest(info=info):
                build_opener.return_value.open.side_effect = [
                    Response(b"test-identity-token"),
                    Response(HEALTH),
                    Response(info),
                ]
                with self.assertRaisesRegex(ValueError, "did not return app-info JSON"):
                    PROBE["verify"](TAG_URL, SERVICE_URL, REVISION)

    @patch("urllib.request.build_opener")
    def test_down_health_fails_before_app_info(self, build_opener):
        opener = build_opener.return_value
        opener.open.side_effect = [
            Response(b"test-identity-token"),
            Response(json.dumps({"status": "DOWN", "revision": REVISION}).encode()),
        ]
        with self.assertRaisesRegex(ValueError, "did not report UP"):
            PROBE["verify"](TAG_URL, SERVICE_URL, REVISION)
        self.assertEqual(opener.open.call_count, 2)

    @patch("urllib.request.build_opener")
    def test_rejects_missing_or_wrong_health_revision_before_app_info(self, build_opener):
        for health in (b'{"status":"UP"}', b'{"status":"UP","revision":"wrong"}'):
            with self.subTest(health=health):
                opener = build_opener.return_value
                opener.open.reset_mock()
                opener.open.side_effect = [Response(b"test-identity-token"), Response(health)]
                with self.assertRaisesRegex(ValueError, "did not report UP for the expected revision"):
                    PROBE["verify"](TAG_URL, SERVICE_URL, REVISION)
                self.assertEqual(opener.open.call_count, 2)

    @patch("urllib.request.build_opener")
    def test_redirect_fails_verification(self, build_opener):
        opener = build_opener.return_value
        opener.open.side_effect = [
            Response(b"test-identity-token"),
            HTTPError(TAG_URL + "/health", 302, "Moved", None, None),
        ]
        with self.assertRaises(HTTPError):
            PROBE["verify"](TAG_URL, SERVICE_URL, REVISION)
        handler = build_opener.call_args.args[0]
        self.assertIsNone(handler().redirect_request(None, None, 302, None, None, SERVICE_URL))

    @patch("urllib.request.build_opener")
    def test_unrelated_host_fails_before_requesting_credentials(self, build_opener):
        with self.assertRaisesRegex(ValueError, "return-check"):
            PROBE["verify"]("https://return-check---other.a.run.app", SERVICE_URL, REVISION)
        build_opener.assert_not_called()
