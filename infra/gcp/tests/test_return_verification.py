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


class Response(io.BytesIO):
    status = 200


class ReturnVerificationTest(unittest.TestCase):
    @patch("urllib.request.build_opener")
    def test_checks_both_paths_on_the_exact_revision(self, build_opener):
        opener = build_opener.return_value
        opener.open.side_effect = [
            Response(b"test-identity-token"),
            Response(json.dumps({"status": "UP", "revision": REVISION}).encode()),
            Response(b'{"id":1,"version":"1.0"}'),
        ]

        PROBE["verify"](TAG_URL, SERVICE_URL, REVISION)

        metadata, health, app_info = [args[0] for args, _ in opener.open.call_args_list]
        self.assertIn("audience=https%3A%2F%2Fsnowman-example-uc.a.run.app", metadata.full_url)
        self.assertEqual(metadata.get_header("Metadata-flavor"), "Google")
        for request, path in ((health, "/health"), (app_info, "/app/info")):
            self.assertEqual(request.full_url, TAG_URL + path)
            self.assertEqual(request.get_method(), "GET")
            self.assertEqual(request.get_header("X-serverless-authorization"), "Bearer test-identity-token")

    @patch("urllib.request.build_opener")
    def test_wrong_revision_fails_before_app_info(self, build_opener):
        opener = build_opener.return_value
        opener.open.side_effect = [
            Response(b"test-identity-token"),
            Response(b'{"status":"UP","revision":"other"}'),
        ]
        with self.assertRaisesRegex(ValueError, "intended revision"):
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
