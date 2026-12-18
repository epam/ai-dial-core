"""Task 1.1 / D3 / D13: the Core admin API client against a stub HTTP server.

Covers the credential headers, the key-listing pagination, the redirect refusal, and the error
mapping (a 4xx body is surfaced whole; a transport failure — a broken connection, a truncated
response, or a 2xx body that is not JSON — is a failed entry, not a crash).
"""

import http.client
import json
import os
import unittest
from unittest import mock

from tools.key_budget_migration import api, plan as plan_module
from tools.key_budget_migration.api import (
    ApiError,
    CoreClient,
    NetworkError,
    encode_path,
    resolve_credential,
)
from tools.key_budget_migration.tests.stub_server import StubCore


class CredentialTest(unittest.TestCase):
    def test_bearer_token_from_environment(self):
        header = resolve_credential(environ={"DIAL_ADMIN_TOKEN": "s3cr3t"})
        self.assertEqual(("Authorization", "Bearer s3cr3t"), header)

    def test_token_env_name_is_configurable(self):
        header = resolve_credential(token_env="MY_TOKEN", environ={"MY_TOKEN": "abc"})
        self.assertEqual(("Authorization", "Bearer abc"), header)

    def test_api_key_header(self):
        header = resolve_credential(token_env="MY_TOKEN", api_key_env="MY_ADMIN_KEY",
                                    environ={"MY_ADMIN_KEY": "k-1"})
        self.assertEqual(("api-key", "k-1"), header)

    def test_missing_credential_is_an_error(self):
        with self.assertRaises(NetworkError):
            resolve_credential(environ={})


class EncodePathTest(unittest.TestCase):
    def test_bracket_is_escaped_but_slashes_survive(self):
        self.assertEqual("acme/key-%5B1m%5D", encode_path("acme/key-[1m]"))

    def test_plain_name_is_unchanged(self):
        self.assertEqual("keys/platform/acme-app", encode_path("keys/platform/acme-app"))


class ClientTest(unittest.TestCase):
    def setUp(self):
        self.core = StubCore()
        self.client = CoreClient(self.core.base_url, "Authorization", "Bearer test")
        self.addCleanup(self.core.close)

    def test_get_key_sends_bearer_header(self):
        @self.core.route("GET", "/v1/keys/platform/acme-app")
        def _route(request):
            return 200, {"project": "acme", "role": "apps"}

        key = self.client.get_key("acme-app")

        self.assertEqual("acme", key["project"])
        sent = self.core.requests_for("GET", "/v1/keys/platform/acme-app")[0]
        self.assertEqual("Bearer test", sent.headers.get("Authorization"))

    def test_get_absent_key_returns_none(self):
        @self.core.route("GET", "/v1/keys/platform/missing")
        def _route(request):
            return 404, "Not found"

        self.assertIsNone(self.client.get_key("missing"))

    def test_other_error_is_surfaced_whole(self):
        @self.core.route("GET", "/v1/keys/platform/acme-app")
        def _route(request):
            return 422, "Policy 'acme/nope' does not exist"

        with self.assertRaises(ApiError) as caught:
            self.client.get_key("acme-app")

        self.assertEqual(422, caught.exception.status)
        self.assertEqual("Policy 'acme/nope' does not exist", caught.exception.body)

    def test_network_failure_is_a_network_error(self):
        client = CoreClient("http://127.0.0.1:1", "Authorization", "Bearer test")
        with self.assertRaises(NetworkError):
            client.get_key("acme-app")

    def test_pagination_follows_next_token(self):
        pages = {
            None: {"items": [{"name": "a"}, {"name": "b"}], "nextToken": "t1"},
            "t1": {"items": [{"name": "c"}], "nextToken": "t2"},
            "t2": {"items": [{"name": "d"}]},
        }

        @self.core.route("GET", "/v1/metadata/keys/platform/")
        def _route(request):
            return 200, pages[request.query.get("token")]

        names = self.client.list_key_names()

        self.assertEqual(["a", "b", "c", "d"], names)
        sent = self.core.requests_for("GET", "/v1/metadata/keys/platform/")
        self.assertEqual(3, len(sent))
        self.assertEqual("true", sent[0].query.get("recursive"))
        self.assertTrue(sent[0].query.get("limit"))
        self.assertNotIn("token", sent[0].query)
        self.assertEqual("t1", sent[1].query.get("token"))
        self.assertEqual("t2", sent[2].query.get("token"))

    def test_put_key_sends_copy_counters_only_when_asked(self):
        @self.core.route("PUT", "/v1/keys/platform/acme-app")
        def _route(request):
            return 200, {"name": "acme-app"}

        self.client.put_key("acme-app", {"project": "acme", "role": "apps"}, copy_counters=True)
        self.client.put_key("acme-app", {"project": "acme", "role": "apps"}, copy_counters=False)

        sent = self.core.requests_for("PUT", "/v1/keys/platform/acme-app")
        self.assertEqual("true", sent[0].query.get("copyCounters"))
        self.assertNotIn("copyCounters", sent[1].query)
        self.assertEqual({"project": "acme", "role": "apps"}, sent[0].json())

    def test_migrate_keys_returns_results(self):
        @self.core.route("POST", "/v1/admin/config/file/migrate")
        def _route(request):
            self.assertEqual({"types": ["keys"]}, request.json())
            return 200, {"results": [{"kind": "Key", "status": "migrated"}]}

        results = self.client.migrate_keys()

        self.assertEqual("migrated", results[0]["status"])

    def test_get_policy_absent_is_none(self):
        @self.core.route("GET", "/v1/policies/platform/acme/key-a")
        def _route(request):
            return 404, "Not found"

        self.assertIsNone(self.client.get_policy("acme/key-a"))


class TransportFailureTest(unittest.TestCase):
    """B4: a transport failure fails one entry, it never aborts the run with a traceback."""

    def setUp(self):
        self.core = StubCore()
        self.client = CoreClient(self.core.base_url, "Authorization", "Bearer test")
        self.addCleanup(self.core.close)

    def test_incomplete_read_is_a_network_error(self):
        with mock.patch("urllib.request.OpenerDirector.open",
                        side_effect=http.client.IncompleteRead(b"")):
            with self.assertRaises(NetworkError):
                self.client.get_key("k")

    def test_bad_status_line_is_a_network_error(self):
        with mock.patch("urllib.request.OpenerDirector.open",
                        side_effect=http.client.BadStatusLine("garbage")):
            with self.assertRaises(NetworkError):
                self.client.get_key("k")

    def test_non_json_2xx_body_is_a_plan_failure_not_an_attribute_error(self):
        # a 2xx body that is not JSON (a proxy or login page) used to come back as a str, and the
        # caller then failed with `'str' object has no attribute 'get'` — no plan, no report
        self.core.route_prefix("GET", "/v1/metadata/keys/platform/",
                               lambda request: (200, "<html>login</html>"))

        class Args:
            out = None
            file_config = None

        self.assertEqual(1, plan_module.run(self.client, Args()))

    def test_non_json_2xx_body_raises_network_error(self):
        @self.core.route("GET", "/v1/keys/platform/k")
        def _route(request):
            return 200, "<html>login</html>"

        with self.assertRaises(NetworkError):
            self.client.get_key("k")

    def test_empty_2xx_body_stays_legal(self):
        # a body-less 200 (or a 204) is not a decode failure: it decodes to None
        @self.core.route("GET", "/v1/keys/platform/k")
        def _route(request):
            return 200, ""

        self.assertIsNone(self.client.get_key("k"))

    def test_nan_literal_in_a_2xx_body_is_a_network_error(self):
        # N1: json.loads parses the bare NaN/Infinity literals by default, so a non-standard body
        # would decode to a float instead of failing like every other non-JSON 2xx body
        for literal in ("NaN", "Infinity", "-Infinity", '{"day": NaN}'):
            with self.subTest(literal=literal):
                @self.core.route("GET", "/v1/keys/platform/const")
                def _route(request, literal=literal):
                    return 200, literal

                with self.assertRaises(NetworkError):
                    self.client.get_key("const")

    def test_a_legitimate_number_still_decodes(self):
        # the guard must not reject ordinary bodies (incl. large decimals)
        @self.core.route("GET", "/v1/keys/platform/k")
        def _route(request):
            return 200, {"project": "P", "day": 1.5e300}

        self.assertEqual("P", self.client.get_key("k")["project"])


class PlainHttpWarningTest(unittest.TestCase):
    """M2: the credential travels in the clear over a plain http:// base URL — warn, do not refuse."""

    def test_plain_http_warns(self):
        warning = api.warn_on_plain_http("http://core.example:8080")

        self.assertIsNotNone(warning)
        self.assertIn("unencrypted", warning)
        self.assertIn("http://core.example:8080", warning)

    def test_https_does_not_warn(self):
        self.assertIsNone(api.warn_on_plain_http("https://core.example"))

    def test_the_warning_is_case_insensitive_and_ignores_other_schemes(self):
        self.assertIsNotNone(api.warn_on_plain_http("HTTP://core.example"))
        self.assertIsNone(api.warn_on_plain_http("/var/run/core.sock"))
        self.assertIsNone(api.warn_on_plain_http(None))

    def test_the_cli_prints_it_before_the_command_runs(self):
        import contextlib
        import io

        from tools.key_budget_migration import cli

        printed = io.StringIO()
        environ = {"MIGRATION_TEST_TOKEN": "t"}
        with mock.patch.dict(os.environ, environ, clear=True):
            with contextlib.redirect_stderr(printed):
                code = cli.main(["plan", "--base-url", "http://127.0.0.1:1",
                                 "--token-env", "MIGRATION_TEST_TOKEN"])

        # the command itself fails to connect, but the warning was printed first
        self.assertNotEqual(0, code)
        self.assertIn("unencrypted", printed.getvalue())


class RedirectTest(unittest.TestCase):
    """D13: the credential header must never follow a redirect, cross-host ones least of all."""

    def setUp(self):
        self.core = StubCore()
        self.other = StubCore()
        self.addCleanup(self.core.close)
        self.addCleanup(self.other.close)
        self.client = CoreClient(self.core.base_url, "Authorization", "Bearer test")
        self.other.route_prefix("GET", "/v1/keys/platform/",
                                lambda request: (200, {"project": "other"}))
        # a 302 to the other host: a proxy or a wrong --base-url doing exactly this would hand the
        # admin token to whoever answers the redirect
        self.core.route_headers("GET", "/v1/keys/platform/k",
                                lambda request: (302, {"Location": self.other.base_url + "/v1/keys/platform/k"}),
                                {"Location": self.other.base_url + "/v1/keys/platform/k"})

    def test_redirect_is_refused_and_the_credential_never_reaches_the_target(self):
        with self.assertRaises(ApiError) as caught:
            self.client.get_key("k")

        self.assertEqual(302, caught.exception.status)
        self.assertEqual([], self.other.requests)


if __name__ == "__main__":
    unittest.main()
