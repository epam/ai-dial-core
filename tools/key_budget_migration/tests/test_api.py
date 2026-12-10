"""Task 1.1 / D3 / D13: the Core admin API client against a stub HTTP server.

Covers the credential headers, the key-listing pagination, and the error mapping (a 4xx body is
surfaced whole; a network failure is a failed entry, not a crash).
"""

import json
import unittest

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


if __name__ == "__main__":
    unittest.main()
