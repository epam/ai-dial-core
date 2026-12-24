"""Task 2.1 / D3-D8, D12, D14: discovery and proposal against a stub Core.

The stub serves the key listing, the key reads, the roles and the policies; the file config is a
fixture written to a temp file. Every assertion is about the plan document the tool produces.
"""

import contextlib
import hashlib
import io
import json
import os
import tempfile
import unittest

from tools.key_budget_migration import plan as plan_module
from tools.key_budget_migration.api import CoreClient
from tools.key_budget_migration.tests.stub_server import StubCore


def sha12(secret):
    return hashlib.sha256(secret.encode("utf-8")).hexdigest()[:12]


class PlanTestCase(unittest.TestCase):
    def setUp(self):
        self.core = StubCore()
        self.addCleanup(self.core.close)
        self.client = CoreClient(self.core.base_url, "Authorization", "Bearer test")
        self._temp_dir = tempfile.TemporaryDirectory()
        self.addCleanup(self._temp_dir.cleanup)

    def _file_config(self, document):
        handle, path = tempfile.mkstemp(suffix=".json", dir=self._temp_dir.name)
        with os.fdopen(handle, "w", encoding="utf-8") as stream:
            json.dump(document, stream)
        return path

    def _serve_listing(self, items, next_token=None):
        @self.core.route("GET", "/v1/metadata/keys/platform/")
        def _route(request):
            body = {"items": [{"name": name} for name in items]}
            if next_token:
                body["nextToken"] = next_token
            return 200, body

    def _serve_keys(self, records_by_name):
        for name, record in records_by_name.items():
            self._serve_key(name, record)

    def _serve_key(self, name, record):
        @self.core.route("GET", "/v1/keys/platform/" + name)
        def _route(request, record=record):
            return 200, record

    def _serve_roles(self, roles_by_name):
        for name, role in roles_by_name.items():
            @self.core.route("GET", "/v1/roles/platform/" + name)
            def _route(request, role=role):
                return 200, role

    def _serve_policy_absent(self, path):
        @self.core.route("GET", "/v1/policies/platform/" + path)
        def _route(request):
            return 404, "Not found"

    def _plan(self, file_config_path=None):
        return plan_module.build_plan(self.client, self.core.base_url, file_config_path)

    def _entry(self, document, name, source=None):
        for entry in document["entries"]:
            if entry["name"] == name and (source is None or entry["source"] == source):
                return entry
        raise AssertionError("no entry named %s in %s" % (name, [e["name"] for e in document["entries"]]))


class DiscoveryTest(PlanTestCase):
    def test_api_key_listed_and_read(self):
        self._serve_listing(["acme-app"])
        self._serve_key("acme-app", {
            "project": "acme", "role": "apps", "secured": True,
            "allowedIpAddressRanges": ["10.0.0.0/8"],
        })
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("acme/key-acme-app")

        entry = self._entry(self._plan(), "acme-app")

        self.assertEqual("keys/platform/acme-app", entry["keyId"])
        self.assertEqual("api", entry["source"])
        self.assertEqual({"project": "acme", "role": "apps", "secured": True,
                          "allowedIpAddressRanges": ["10.0.0.0/8"]}, entry["observedRecord"])
        self.assertNotIn("key", entry["observedRecord"])
        self.assertNotIn("budget", entry["observedRecord"])

    def test_read_envelope_name_and_status_are_stripped(self):
        # E1: Core's key GET is projectItem — the stored Key plus name and status:"valid". Key has
        # neither field, so echoing them in the bind PUT body gets 400 "unrecognized field". The
        # observed record must drop the whole GET envelope, not only the write-only secret/id.
        self._serve_listing(["acme-app"])
        self._serve_key("acme-app", {
            "name": "keys/platform/acme-app", "status": "valid",
            "project": "acme", "role": "apps",
        })
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("acme/key-acme-app")

        entry = self._entry(self._plan(), "acme-app")

        self.assertNotIn("name", entry["observedRecord"])
        self.assertNotIn("status", entry["observedRecord"])
        self.assertEqual({"project": "acme", "role": "apps"}, entry["observedRecord"])

    def test_listing_pagination_collects_every_key(self):
        self._serve_listing(["a"], next_token="page2")
        # second page: the same route is hit with ?token=page2
        original = self.core._routes[("GET", "/v1/metadata/keys/platform/")]

        @self.core.route("GET", "/v1/metadata/keys/platform/")
        def _route(request):
            if request.query.get("token") == "page2":
                return 200, {"items": [{"name": "b"}]}
            return original(request)

        self._serve_keys({"a": {"project": "P", "role": "r"}, "b": {"project": "P", "role": "r"}})
        self._serve_roles({"r": {"costLimit": {"day": 1}}})
        self._serve_policy_absent("P/key-a")
        self._serve_policy_absent("P/key-b")

        names = sorted(e["name"] for e in self._plan()["entries"])
        self.assertEqual(["a", "b"], names)

    def test_roles_ladder_blob_then_file_then_file_view(self):
        self._serve_listing(["k"])
        self._serve_key("k", {"project": "P", "role": "onlyfile"})
        self._serve_policy_absent("P/key-k")
        # blob role absent; file config supplies it
        file_config = self._file_config({"roles": {"onlyfile": {"costLimit": {"day": 7, "month": 70}}}})

        entry = self._entry(self._plan(file_config), "k")

        self.assertEqual(7, entry["target"]["day"])
        self.assertEqual(70, entry["target"]["month"])
        # and the file-view fallback when neither blob nor file config has it
        self.core.requests.clear()
        self._serve_listing(["k"])
        self._serve_key("k", {"project": "P", "role": "onlyview"})
        self._serve_policy_absent("P/key-k")

        @self.core.route("GET", "/v1/admin/config/file/roles/onlyview")
        def _route(request):
            return 200, {"costLimit": {"day": 3, "month": 30}}

        entry = self._entry(self._plan(), "k")
        self.assertEqual(3, entry["target"]["day"])


class FileKeyTest(PlanTestCase):
    def test_declared_id_resolves_to_its_path_element(self):
        self._serve_listing([])
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("E2E-Project/key-e2e-named-file-key")
        file_config = self._file_config({"keys": {
            "named-secret": {"id": "keys/platform/e2e-named-file-key", "project": "E2E-Project", "role": "apps"},
        }})

        entry = self._entry(self._plan(file_config), "e2e-named-file-key")

        self.assertEqual("keys/platform/e2e-named-file-key", entry["keyId"])
        self.assertEqual("file", entry["source"])
        self.assertEqual("move", entry["status"])
        self.assertNotIn("id", entry["observedRecord"])
        self.assertEqual({"project": "E2E-Project", "role": "apps"}, entry["observedRecord"])

    def test_file_key_observed_record_is_stripped_of_the_envelope(self):
        # E1: the file-key bind body is built from the same observed record, so a file record that
        # carries the read-only GET envelope (a pasted key GET) yields a clean bind body too.
        self._serve_listing([])
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("E2E-Project/key-e2e-named-file-key")
        file_config = self._file_config({"keys": {
            "named-secret": {"id": "keys/platform/e2e-named-file-key", "name": "keys/platform/e2e-named-file-key",
                             "status": "valid", "project": "E2E-Project", "role": "apps"},
        }})

        entry = self._entry(self._plan(file_config), "e2e-named-file-key")

        self.assertNotIn("name", entry["observedRecord"])
        self.assertNotIn("status", entry["observedRecord"])
        self.assertEqual({"project": "E2E-Project", "role": "apps"}, entry["observedRecord"])

    def test_declared_id_is_stripped_like_core_fixed_length_substring(self):
        # N10b: Core computes the name as fileKey.getId().substring(Key.ID_PREFIX.length()) with no
        # startsWith guard, so the tool mirrors the fixed-length strip exactly (a malformed id
        # without the prefix surfaces as a visible failed bind, never a silent wrong name).
        prefix_len = len(plan_module.KEY_ID_PREFIX)
        self.assertEqual("e2e-named-file-key",
                         plan_module.resolved_file_key_name({"id": "keys/platform/e2e-named-file-key"}, "s"))
        self.assertEqual("oops"[prefix_len:],
                         plan_module.resolved_file_key_name({"id": "oops"}, "s"))

    def test_id_less_key_gets_the_derived_hash_name(self):
        self._serve_listing([])
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        derived = "e2e-project-" + sha12("hash-secret")
        self._serve_policy_absent("E2E-Project/key-%s" % derived)
        file_config = self._file_config({"keys": {
            "hash-secret": {"project": "E2E-Project", "role": "apps"},
        }})

        entry = self._entry(self._plan(file_config), derived)

        self.assertEqual("keys/platform/" + derived, entry["keyId"])
        self.assertEqual("move", entry["status"])

    def test_invalid_project_uses_the_bare_hash(self):
        self._serve_listing([])
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        # a project with a '/' is not a valid name, so the endpoint would use the bare hash
        derived = sha12("hash-secret")
        file_config = self._file_config({"keys": {
            "hash-secret": {"project": "a/b", "role": "apps"},
        }})

        entry = self._entry(self._plan(file_config), derived)

        # the project is not a cost-object name, so no proposal is possible (D7)
        self.assertEqual("unproposed", entry["status"])
        self.assertIn("project", entry["reason"])

    def test_free_name_is_a_move(self):
        self._serve_listing([])
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("acme/key-acme-app")
        file_config = self._file_config({"keys": {
            "secret": {"id": "keys/platform/acme-app", "project": "acme", "role": "apps"},
        }})

        entry = self._entry(self._plan(file_config), "acme-app")

        self.assertEqual("move", entry["status"])
        self.assertEqual("acme/key-acme-app", entry["target"]["policyPath"])

    def test_occupant_same_project_and_roles_is_a_bind_with_warning(self):
        self._serve_listing(["acme-app"])
        self._serve_key("acme-app", {"project": "acme", "role": "apps"})
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("acme/key-acme-app")
        file_config = self._file_config({"keys": {
            "secret": {"id": "keys/platform/acme-app", "project": "acme", "role": "apps"},
        }})

        entry = self._entry(self._plan(file_config), "acme-app", source="file")

        self.assertEqual("bind", entry["status"])
        self.assertTrue(entry["nameOccupied"])
        self.assertTrue(any("cannot see secrets" in w for w in entry["warnings"]))

    def test_occupant_bound_to_target_is_already_bound(self):
        self._serve_listing(["acme-app"])
        self._serve_key("acme-app", {"project": "acme", "role": "apps",
                                    "budget": {"policy": "acme/key-acme-app", "costObject": "acme"}})
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        file_config = self._file_config({"keys": {
            "secret": {"id": "keys/platform/acme-app", "project": "acme", "role": "apps"},
        }})

        entry = self._entry(self._plan(file_config), "acme-app", source="file")

        self.assertEqual("already-bound", entry["status"])

    def test_occupant_bound_to_another_policy_is_a_bind_with_the_observed_binding(self):
        # the contract H2's apply relies on: a file key whose resolved name is held by a same-identity
        # blob key bound to another policy is a ``bind`` entry, and the occupant's binding is recorded
        # as ``observedBinding`` so apply re-points it instead of refusing it as drift (D12)
        occupant_binding = {"policy": "acme/other-policy", "costObject": "acme"}
        self._serve_listing(["acme-app"])
        self._serve_key("acme-app", {"project": "acme", "role": "apps", "budget": occupant_binding})
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("acme/key-acme-app")
        file_config = self._file_config({"keys": {
            "secret": {"id": "keys/platform/acme-app", "project": "acme", "role": "apps"},
        }})

        entry = self._entry(self._plan(file_config), "acme-app", source="file")

        self.assertEqual("bind", entry["status"])
        self.assertTrue(entry["nameOccupied"])
        self.assertEqual(occupant_binding, entry["observedBinding"])
        self.assertEqual("acme/key-acme-app", entry["target"]["policyPath"])

    def test_moved_file_key_is_listed_once_not_twice(self):
        # E3: after a rebuild the blob the move landed at is at the file key's resolved name while
        # the file still declares it. The plan must emit a single entry for that name (the file
        # entry, whose status the occupancy decides), never both an api and a file entry — the blob
        # key stands for the file key (D11/D12), so listing both is a double bind at one name.
        self._serve_listing(["acme-app"])
        self._serve_key("acme-app", {"project": "acme", "role": "apps"})
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("acme/key-acme-app")
        file_config = self._file_config({"keys": {
            "secret": {"id": "keys/platform/acme-app", "project": "acme", "role": "apps"},
        }})

        document = self._plan(file_config)

        entries = [e for e in document["entries"] if e["name"] == "acme-app"]
        self.assertEqual(1, len(entries), "the moved file key must be listed once: %s"
                         % [(e["name"], e["source"]) for e in document["entries"]])
        self.assertEqual("file", entries[0]["source"])
        self.assertEqual("bind", entries[0]["status"])

    def test_moved_file_key_already_bound_is_listed_once(self):
        # E3, bound arm: the blob occupant already carries the plan's target budget, so the single
        # entry is already-bound (not a second bind entry alongside it).
        self._serve_listing(["acme-app"])
        self._serve_key("acme-app", {"project": "acme", "role": "apps",
                                     "budget": {"policy": "acme/key-acme-app", "costObject": "acme"}})
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        file_config = self._file_config({"keys": {
            "secret": {"id": "keys/platform/acme-app", "project": "acme", "role": "apps"},
        }})

        document = self._plan(file_config)

        entries = [e for e in document["entries"] if e["name"] == "acme-app"]
        self.assertEqual(1, len(entries))
        self.assertEqual("file", entries[0]["source"])
        self.assertEqual("already-bound", entries[0]["status"])

    def test_blob_key_not_named_by_any_file_key_is_still_listed(self):
        # the de-dup drops only the blob key a file entry stands for: a blob key with no file
        # counterpart is still listed as an api entry
        self._serve_listing(["acme-app", "acme-other"])
        self._serve_key("acme-app", {"project": "acme", "role": "apps"})
        self._serve_key("acme-other", {"project": "acme", "role": "apps"})
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("acme/key-acme-app")
        self._serve_policy_absent("acme/key-acme-other")
        file_config = self._file_config({"keys": {
            "secret": {"id": "keys/platform/acme-app", "project": "acme", "role": "apps"},
        }})

        document = self._plan(file_config)

        names = sorted((e["name"], e["source"]) for e in document["entries"])
        self.assertEqual([("acme-app", "file"), ("acme-other", "api")], names)

    def test_different_identity_collision_keeps_both_entries(self):
        # a blob key at the file key's resolved name but of another identity is *not* what the file
        # entry stands for: the file entry is unproposed ("taken by a different key"), and the blob
        # key stays listed as its own bindable api entry — the de-dup drops only a same-identity
        # occupant (E3)
        self._serve_listing(["acme-app"])
        self._serve_key("acme-app", {"project": "OTHER", "role": "apps"})
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("OTHER/key-acme-app")
        file_config = self._file_config({"keys": {
            "secret": {"id": "keys/platform/acme-app", "project": "acme", "role": "apps"},
        }})

        document = self._plan(file_config)

        entries = {(e["name"], e["source"]): e["status"] for e in document["entries"]}
        self.assertEqual("unproposed", entries[("acme-app", "file")])
        self.assertEqual("bind", entries[("acme-app", "api")])

    def test_occupant_of_other_project_is_unproposed(self):
        self._serve_listing(["acme-app"])
        self._serve_key("acme-app", {"project": "OTHER", "role": "apps"})
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        file_config = self._file_config({"keys": {
            "secret": {"id": "keys/platform/acme-app", "project": "acme", "role": "apps"},
        }})

        entry = self._entry(self._plan(file_config), "acme-app", source="file")

        self.assertEqual("unproposed", entry["status"])
        self.assertIn("taken by a different key", entry["reason"])

    def test_declared_id_and_id_less_key_resolve_distinctly(self):
        self._serve_listing([])
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("E2E-Project/key-e2e-named-file-key")
        derived = "e2e-project-" + sha12("hash-secret")
        self._serve_policy_absent("E2E-Project/key-%s" % derived)
        file_config = self._file_config({"keys": {
            "named-secret": {"id": "keys/platform/e2e-named-file-key", "project": "E2E-Project", "role": "apps"},
            "hash-secret": {"project": "E2E-Project", "role": "apps"},
        }})

        document = self._plan(file_config)

        self.assertEqual("e2e-named-file-key", self._entry(document, "e2e-named-file-key")["name"])
        self.assertEqual(derived, self._entry(document, derived)["name"])


class ProposalTest(PlanTestCase):
    def _one_api_key(self, record, roles, policy_path=None, stored_policy=None):
        self._serve_listing(["k"])
        self._serve_key("k", record)
        self._serve_roles(roles)
        if policy_path is None:
            self._serve_policy_absent((record.get("project") or "") + "/key-k")
        else:
            self._serve_policy(policy_path, stored_policy)
        return self._entry(self._plan(), "k")

    def _serve_policy(self, path, body):
        @self.core.route("GET", "/v1/policies/platform/" + path)
        def _route(request, body=body):
            return 200, body

    def test_composite_is_the_max_per_window_over_roles(self):
        entry = self._one_api_key(
            {"project": "P", "roles": ["a", "b"]},
            {"a": {"costLimit": {"day": 5, "month": 100, "week": 111, "minute": 10}},
             "b": {"costLimit": {"day": 20, "month": 50, "week": 777, "minute": 60}}})

        self.assertEqual(20, entry["target"]["day"])
        self.assertEqual(100, entry["target"]["month"])
        # minute and week are dropped, named per key
        self.assertTrue(any("minute" in w for w in entry["warnings"]))
        self.assertTrue(any("week" in w for w in entry["warnings"]))

    def test_default_role_fallback_when_no_role_sets_a_limit(self):
        entry = self._one_api_key(
            {"project": "P", "role": "plain"},
            {"plain": {"limits": {}},
             "default": {"costLimit": {"day": 5, "month": 50}}})

        self.assertEqual(5, entry["target"]["day"])
        self.assertEqual(50, entry["target"]["month"])

    def test_unlimited_sentinel_is_never_mapped(self):
        entry = self._one_api_key(
            {"project": "P", "role": "r"},
            {"r": {"costLimit": {"day": 9223372036854775807, "month": 100}}})

        self.assertIsNone(entry["target"]["day"])
        self.assertEqual(100, entry["target"]["month"])

    def test_both_windows_unlimited_is_unproposed(self):
        entry = self._one_api_key(
            {"project": "P", "role": "r"},
            {"r": {"costLimit": {"day": 9223372036854775807, "month": 9223372036854775807}}})

        self.assertEqual("unproposed", entry["status"])
        self.assertIn("no cost ceiling", entry["reason"])

    def test_zero_window_is_not_a_ceiling(self):
        # a policy amount must be greater than 0, so a zero window is not a ceiling: it is dropped
        # like the sentinel, and when both windows are zero the key is unproposed — naming the first
        # zero window it hit — with no representable budget (D6)
        entry = self._one_api_key(
            {"project": "P", "role": "r"},
            {"r": {"costLimit": {"day": 0, "month": 0}}})

        self.assertEqual("unproposed", entry["status"])
        self.assertIn("zero", entry["reason"])
        self.assertIn("day", entry["reason"])

    def test_zero_day_with_a_month_amount_is_unproposed(self):
        # D6 review amendment: a budget cannot state a zero window, so a zero day is a hard block the
        # tool will not silently drop (a month-only 500 would hand the key more headroom than it has
        # today). The key is unproposed with a reason naming the window, not planned month-only.
        entry = self._one_api_key(
            {"project": "P", "role": "r"},
            {"r": {"costLimit": {"day": 0, "month": 100}}})

        self.assertEqual("unproposed", entry["status"])
        self.assertIn("day", entry["reason"])
        self.assertIn("zero", entry["reason"])
        self.assertNotIn("month", entry["reason"])

    def test_no_cost_limit_anywhere_is_unproposed(self):
        entry = self._one_api_key(
            {"project": "P", "role": "plain"},
            {"plain": {"limits": {}}, "default": {"limits": {}}})

        self.assertEqual("unproposed", entry["status"])

    def test_invalid_project_is_unproposed(self):
        entry = self._one_api_key(
            {"project": "a/b", "role": "r"},
            {"r": {"costLimit": {"day": 10, "month": 200}}})

        self.assertEqual("unproposed", entry["status"])
        self.assertIn("project", entry["reason"])

    def test_taken_policy_path_is_unproposed(self):
        entry = self._one_api_key(
            {"project": "P", "role": "r"},
            {"r": {"costLimit": {"day": 10, "month": 200}}},
            policy_path="P/key-k",
            stored_policy={"priority": 1, "kind": "budget", "quantity": "cost", "object": "*",
                           "per": ["subject"], "cost": {"day": 999, "month": 999}})

        self.assertEqual("unproposed", entry["status"])
        self.assertIn("taken", entry["reason"])

    def test_matching_policy_at_path_is_reused(self):
        body = plan_module.policy_body(10, 200)
        entry = self._one_api_key(
            {"project": "P", "role": "r"},
            {"r": {"costLimit": {"day": 10, "month": 200}}},
            policy_path="P/key-k",
            stored_policy=body)

        self.assertEqual("bind", entry["status"])
        self.assertEqual(body, entry["observedPolicy"])

    def test_policy_body_shape(self):
        entry = self._one_api_key(
            {"project": "P", "role": "r"},
            {"r": {"costLimit": {"day": 10, "month": 200}}})
        # the plan's policy is subject-less, budget, cost, priority 100, object '*', per subject
        self.assertEqual(100, entry["target"]["priority"])
        self.assertNotIn("subject", plan_module.policy_body(10, 200))

    def test_proposal_marks_a_zero_day_window_unproposed_naming_day(self):
        # the reviewer's scenario at the unit seam: {day: 0, month: 500} must not become month-only
        roles = {"r": {"costLimit": {"day": 0, "month": 500}}}

        target, reason, _warnings, _stored = plan_module._proposal(
            _NoPolicies(), "k", {"project": "P", "role": "r"}, roles, {"P": 1})

        self.assertIsNone(target)
        self.assertIn("day", reason)
        self.assertIn("zero", reason)

    def test_bound_api_key_is_already_bound(self):
        entry = self._one_api_key(
            {"project": "P", "role": "r", "budget": {"policy": "P/key-k", "costObject": "P"}},
            {"r": {"costLimit": {"day": 10, "month": 200}}})

        self.assertEqual("already-bound", entry["status"])
        self.assertEqual({"policy": "P/key-k", "costObject": "P"}, entry["observedBinding"])


class CopyCountersTest(PlanTestCase):
    def test_sole_key_of_project_gets_copy_counters(self):
        self._serve_listing(["solo"])
        self._serve_key("solo", {"project": "Solo", "role": "r"})
        self._serve_roles({"r": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("Solo/key-solo")

        entry = self._entry(self._plan(), "solo")

        self.assertTrue(entry["target"]["copyCounters"])
        self.assertEqual([], entry["warnings"])

    def test_shared_project_turns_copy_counters_off_with_warning(self):
        self._serve_listing(["a", "b"])
        self._serve_keys({"a": {"project": "Shared", "role": "r"}, "b": {"project": "Shared", "role": "r"}})
        self._serve_roles({"r": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("Shared/key-a")
        self._serve_policy_absent("Shared/key-b")

        document = self._plan()

        for name in ("a", "b"):
            entry = self._entry(document, name)
            self.assertFalse(entry["target"]["copyCounters"])
            self.assertTrue(any("copyCounters is off" in w for w in entry["warnings"]))

    def test_moved_file_key_of_a_sole_project_keeps_copy_counters(self):
        # F1: a moved file key is one key, not two — the blob occupant at its resolved name and the
        # file entry it stands for are the same key (the same-identity pair the de-dup already drops
        # from the listing). Counting it both as an api record and as the file entry would flip
        # copyCounters off for the project's sole key, and the second-pass apply would bind without
        # the counter copy — the exact silent loss of this period's spend D8 rejects. The plan counts
        # the pair once, so the flag stays on and the wrong "holds more than one key" warning is not
        # emitted.
        self._serve_listing(["acme-app"])
        self._serve_key("acme-app", {"project": "acme", "role": "apps"})
        self._serve_roles({"apps": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("acme/key-acme-app")
        file_config = self._file_config({"keys": {
            "secret": {"id": "keys/platform/acme-app", "project": "acme", "role": "apps"},
        }})

        entry = self._entry(self._plan(file_config), "acme-app", source="file")

        self.assertEqual("bind", entry["status"])
        self.assertTrue(entry["target"]["copyCounters"])
        self.assertFalse(any("more than one key" in w for w in entry["warnings"]))


class PlanCommandTest(PlanTestCase):
    """F4: ``plan`` reports operator mistakes as messages, and refuses to destroy a reviewed plan."""

    def _args(self, out, file_config=None, force=False):
        class Args:
            pass
        args = Args()
        args.out = out
        args.file_config = file_config
        args.force = force
        return args

    def _one_key(self):
        self._serve_listing(["k"])
        self._serve_key("k", {"project": "P", "role": "r"})
        self._serve_roles({"r": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("P/key-k")

    def test_missing_file_config_is_a_message_not_a_traceback(self):
        missing = os.path.join(self._temp_dir.name, "no-such-file.json")

        with contextlib.redirect_stderr(io.StringIO()) as errors:
            code = plan_module.run(self.client, self._args(
                os.path.join(self._temp_dir.name, "plan.json"), file_config=missing))

        self.assertEqual(1, code)
        self.assertIn("no-such-file.json", errors.getvalue())

    def test_unwritable_out_is_a_message_not_a_traceback(self):
        self._one_key()
        bad = os.path.join(self._temp_dir.name, "no-such-dir", "plan.json")

        with contextlib.redirect_stderr(io.StringIO()) as errors:
            code = plan_module.run(self.client, self._args(bad))

        self.assertEqual(1, code)
        self.assertTrue(errors.getvalue())

    def test_existing_plan_is_not_overwritten_by_default(self):
        # a reviewed plan's hand-edited targets live in the file; a silent overwrite is how they are
        # lost, so the writer refuses and names the flag
        self._one_key()
        out = os.path.join(self._temp_dir.name, "plan.json")
        with open(out, "w", encoding="utf-8") as stream:
            stream.write('{"hand": "edited"}')

        with contextlib.redirect_stderr(io.StringIO()) as errors:
            code = plan_module.run(self.client, self._args(out))

        self.assertEqual(1, code)
        self.assertIn("--force", errors.getvalue())
        with open(out, "r", encoding="utf-8") as stream:
            self.assertEqual({"hand": "edited"}, json.load(stream))

    def test_force_overwrites(self):
        self._one_key()
        out = os.path.join(self._temp_dir.name, "plan.json")
        with open(out, "w", encoding="utf-8") as stream:
            stream.write('{"hand": "edited"}')

        self.assertEqual(0, plan_module.run(self.client, self._args(out, force=True)))

        with open(out, "r", encoding="utf-8") as stream:
            document = json.load(stream)
        self.assertIn("entries", document)
        self.assertEqual(1, len(document["entries"]))

    def test_a_fresh_path_needs_no_force(self):
        self._one_key()
        out = os.path.join(self._temp_dir.name, "fresh-plan.json")

        self.assertEqual(0, plan_module.run(self.client, self._args(out)))

        self.assertTrue(os.path.exists(out))


class E2eHarnessPlanWriteTest(unittest.TestCase):
    """The e2e harness writes its plan repeatedly over one path, so every call must pass force (R1).

    The harness needs a live compose stack and runs in no CI, so its plan writes are checked here
    statically: with `write_plan` refusing an existing path by default, a call without `force` would
    raise an uncaught ValueError mid-run and the harness would crash where no unit test could see it.
    """

    def test_every_harness_write_plan_call_passes_force(self):
        import ast

        path = os.path.join(os.path.dirname(__file__), "..", "e2e", "run_e2e.py")
        with open(path, "r", encoding="utf-8") as stream:
            tree = ast.parse(stream.read())
        calls = [node for node in ast.walk(tree)
                 if isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute)
                 and node.func.attr == "write_plan"]
        self.assertTrue(calls, "the e2e harness should write the plan")
        for call in calls:
            with self.subTest(line=call.lineno):
                forced = [keyword for keyword in call.keywords if keyword.arg == "force"]
                self.assertTrue(forced, "run_e2e.py:%d write_plan must pass force" % call.lineno)
                self.assertIsInstance(forced[0].value, ast.Constant)
                self.assertTrue(forced[0].value.value)

    def test_the_harness_imports(self):
        import importlib

        module = importlib.import_module("tools.key_budget_migration.e2e.run_e2e")
        self.assertTrue(hasattr(module, "main"))


class SummaryTest(PlanTestCase):
    def test_no_secret_in_the_plan_document(self):
        self._serve_listing(["k"])
        self._serve_key("k", {"project": "P", "role": "r"})
        self._serve_roles({"r": {"costLimit": {"day": 10, "month": 200}}})
        self._serve_policy_absent("P/key-k")
        file_config = self._file_config({"keys": {
            "file-secret-value": {"id": "keys/platform/fk", "project": "P", "role": "r"},
        }})
        self._serve_policy_absent("P/key-fk")

        serialized = json.dumps(self._plan(file_config))

        self.assertNotIn("file-secret-value", serialized)
        self.assertNotIn("Bearer", serialized)


class _NoPolicies:
    """A client stub: ``_proposal`` reads the policy path, and every path here is empty."""

    def get_policy(self, path):
        return None


class ZeroWindowReasonTest(unittest.TestCase):
    def test_reason_is_the_documented_text(self):
        self.assertEqual(
            "the day limit is zero: a budget cannot state a zero window — disable or remove the "
            "key, or correct the roles' cost limit and re-run plan",
            plan_module.ZERO_WINDOW_REASON % "day")
        self.assertIn("the month limit is zero", plan_module.ZERO_WINDOW_REASON % "month")

    def test_the_plan_document_is_json_writable_with_the_reason(self):
        # the reason carries an em dash and a non-ASCII apostrophe; the plan is written as UTF-8 JSON
        document = {"reason": plan_module.ZERO_WINDOW_REASON % "day"}
        self.assertIn("zero window", json.loads(json.dumps(document))["reason"])


class UnresolvedRoleTest(ProposalTest):
    def test_role_that_resolves_nowhere_is_warned_on_the_key(self):
        # #10: the composite falls back to `default`; the operator must be told, or the proposal can
        # differ from what the limiter enforces without a word
        self._serve_listing(["k"])
        self._serve_key("k", {"project": "P", "role": "ghost"})
        self._serve_roles({"default": {"costLimit": {"day": 5, "month": 50}}})
        self._serve_policy_absent("P/key-k")

        entry = self._entry(self._plan(), "k")

        self.assertEqual("bind", entry["status"])
        self.assertEqual(5, entry["target"]["day"])
        self.assertTrue(any("ghost" in w and "resolves nowhere" in w for w in entry["warnings"]),
                        entry["warnings"])

    def test_a_role_that_does_resolve_is_not_warned(self):
        entry = self._one_api_key(
            {"project": "P", "role": "r"},
            {"r": {"costLimit": {"day": 10, "month": 200}}})

        self.assertFalse(any("resolves nowhere" in w for w in entry["warnings"]), entry["warnings"])


class KeyNameElementTest(ProposalTest):
    def test_key_name_with_a_slash_is_unproposed_not_a_plan_error(self):
        # #13: the policy path is <costObject>/key-<name>, so a name that is not one path element
        # yields a path apply refuses with a whole-plan PlanError. It must fail this one entry.
        self._serve_listing(["acme/app"])
        self._serve_key("acme/app", {"project": "P", "role": "r"})
        self._serve_roles({"r": {"costLimit": {"day": 10, "month": 200}}})

        entry = self._entry(self._plan(), "acme/app")

        self.assertEqual("unproposed", entry["status"])
        self.assertIn("path element", entry["reason"])

    def test_key_name_with_a_percent_is_unproposed(self):
        # a '%' cannot travel a URL path unescaped, so the listing itself is served by name: the
        # element check is what makes this one entry unproposed, not a PlanError for the whole plan
        target, reason, _warnings, _stored = plan_module._proposal(
            _NoPolicies(), "acme%app", {"project": "P", "role": "r"},
            {"r": {"costLimit": {"day": 10, "month": 200}}}, {"P": 1})

        self.assertIsNone(target)
        self.assertIn("path element", reason)

    def test_a_valid_key_name_is_still_proposed(self):
        entry = self._one_api_key(
            {"project": "P", "role": "r"},
            {"r": {"costLimit": {"day": 10, "month": 200}}})

        self.assertEqual("bind", entry["status"])


class NonFiniteLimitTest(PlanTestCase):
    """M3: a NaN/Infinity role limit is not a ceiling — it must not reach the plan as a bare NaN."""

    def _proposal(self, cost_limit):
        return plan_module._proposal(_NoPolicies(), "k", {"project": "P", "role": "r"},
                                     {"r": {"costLimit": cost_limit}}, {"P": 1})

    def test_nan_day_is_not_carried_and_the_entry_warns(self):
        target, reason, warnings, _stored = self._proposal({"day": float("nan"), "month": 100})

        self.assertIsNotNone(target)
        self.assertIsNone(target["day"])
        self.assertEqual(100, target["month"])
        self.assertTrue(any("day" in w and "finite" in w for w in warnings), warnings)

    def test_infinity_month_is_not_carried(self):
        target, _reason, warnings, _stored = self._proposal({"day": 10, "month": float("inf")})

        self.assertIsNotNone(target)
        self.assertIsNone(target["month"])
        self.assertTrue(any("month" in w and "finite" in w for w in warnings), warnings)

    def test_both_windows_non_finite_is_unproposed(self):
        target, reason, _warnings, _stored = self._proposal({"day": float("nan"),
                                                             "month": float("inf")})

        self.assertIsNone(target)
        self.assertIn("no cost ceiling", reason)

    def test_the_plan_document_carries_no_nan(self):
        # the contract M3 protects: the target a NaN limit produces must be strict-JSON serializable
        # (no bare NaN), because apply refuses a whole plan that carries one
        target, _reason, _warnings, _stored = self._proposal({"day": 10, "month": float("nan")})

        self.assertIsNone(target["month"])
        # strict JSON: allow_nan=False is what a non-standard NaN would break
        self.assertIn("10", json.dumps(target, allow_nan=False))

    def test_a_real_number_is_untouched(self):
        target, _reason, warnings, _stored = self._proposal({"day": 10, "month": 200})

        self.assertEqual(10, target["day"])
        self.assertEqual(200, target["month"])
        self.assertFalse(any("finite" in w for w in warnings), warnings)

    def test_the_max_long_sentinel_is_still_unlimited_not_non_finite(self):
        # the unlimited sentinel is a finite int; it must keep taking the D6 unlimited path
        target, _reason, warnings, _stored = self._proposal({"day": plan_module.UNLIMITED,
                                                             "month": 100})

        self.assertIsNone(target["day"])
        self.assertEqual(100, target["month"])
        self.assertFalse(any("finite" in w for w in warnings), warnings)


class EntityNamePatternTest(unittest.TestCase):
    def test_trailing_newline_is_not_a_valid_element(self):
        # #11: `re.match` with `$` accepts "foo\n" where Core's `matcher.matches()` does not, and the
        # two uses of the pattern then diverge (the plan prefixes a hash name Core derives bare)
        self.assertTrue(plan_module.is_valid_element("foo"))
        self.assertFalse(plan_module.is_valid_element("foo\n"))
        self.assertFalse(plan_module.is_valid_element("\nfoo"))
        self.assertFalse(plan_module.is_valid_element(""))

    def test_derive_hash_name_uses_the_bare_hash_for_a_newline_project(self):
        digest = sha12("secret")
        self.assertEqual(digest, plan_module.derive_hash_name("secret", "foo\n"))
        self.assertEqual("foo-" + digest, plan_module.derive_hash_name("secret", "foo"))

    def test_brackets_are_still_valid(self):
        # ENTITY_NAME_PATTERN allows [ and ]; the plan must keep accepting them (a policy name is
        # percent-encoded on the wire, not rejected here)
        self.assertTrue(plan_module.is_valid_element("key-[1m]"))


if __name__ == "__main__":
    unittest.main()
