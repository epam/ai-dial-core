"""Task 3.1 / 3.3 / D2, D4, D5, D8-D12, D15: ``apply`` against a stub Core.

The stub models Core's stores: the policy records, the blob keys, the file keys and the roles. It
reflects each write back into its stores, so a second run sees what the first wrote. Assertions are
about what ``apply`` sends, the outcomes it reports and the run report it writes.
"""

import datetime
import hashlib
import json
import os
import tempfile
import unittest

from tools.key_budget_migration import apply as apply_module
from tools.key_budget_migration import plan as plan_module
from tools.key_budget_migration import api
from tools.key_budget_migration.api import CoreClient
from tools.key_budget_migration.tests.stub_server import StubCore


class FakeCore:
    """A stub Core that keeps policy, blob-key, file-key and role state and serves the admin API."""

    def __init__(self, stub, policies=None, keys=None, file_keys=None, roles=None):
        self.stub = stub
        self.policies = dict(policies or {})
        self.keys = dict(keys or {})          # name -> record (with budget once written)
        self.file_keys = dict(file_keys or {})  # secret -> record
        self.roles = dict(roles or {})
        self.refuse_key_put = {}              # name -> (status, body)
        self.refuse_key_get = {}              # name -> (status, body)
        self.refuse_policy_get = {}           # path -> (status, body)
        self.fail_listing = None              # (status, body) for the key listing
        self.migrate_refusal = None           # (status, body) for the migrate endpoint
        self.migrate_skip_secrets = set()     # secrets the migrate endpoint finds "already in blob"
        stub.route_prefix("GET", "/v1/metadata/keys/platform/", self._listing)
        stub.route_prefix("GET", "/v1/keys/platform/", self._get_key)
        stub.route_prefix("PUT", "/v1/keys/platform/", self._put_key)
        stub.route_prefix("GET", "/v1/policies/platform/", self._get_policy)
        stub.route_prefix("PUT", "/v1/policies/platform/", self._put_policy)
        stub.route_prefix("GET", "/v1/roles/platform/", self._get_role)

    @staticmethod
    def _name(request, prefix):
        return request.path[len(prefix):]

    def _listing(self, request):
        if self.fail_listing is not None:
            return self.fail_listing
        return 200, {"items": [{"name": name} for name in sorted(self.keys)]}

    def _get_key(self, request):
        name = self._name(request, "/v1/keys/platform/")
        if name in self.refuse_key_get:
            return self.refuse_key_get[name]
        record = self.keys.get(name)
        return (200, record) if record is not None else (404, "Not found")

    def _put_key(self, request):
        name = self._name(request, "/v1/keys/platform/")
        if name in self.refuse_key_put:
            return self.refuse_key_put[name]
        # Core preserves the stored secret on an omitted key; the stub keeps the record as sent.
        self.keys[name] = request.json()
        return 200, {"name": name}

    def _get_policy(self, request):
        path = self._name(request, "/v1/policies/platform/")
        if path in self.refuse_policy_get:
            return self.refuse_policy_get[path]
        body = self.policies.get(path)
        return (200, body) if body is not None else (404, "Not found")

    def _put_policy(self, request):
        path = self._name(request, "/v1/policies/platform/")
        self.policies[path] = request.json()
        return 200, {"name": path}

    def _get_role(self, request):
        name = self._name(request, "/v1/roles/platform/")
        role = self.roles.get(name)
        return (200, role) if role is not None else (404, "Not found")

    def add_file_keys_route(self):
        def _migrate(request):
            if self.migrate_refusal is not None:
                return self.migrate_refusal
            results = []
            for secret, record in self.file_keys.items():
                name = plan_module.resolved_file_key_name(record, secret)
                if name in self.keys or secret in self.migrate_skip_secrets:
                    results.append({"kind": "Key", "status": "skipped", "reason": "already in blob",
                                    "resourceUrl": "keys/platform/" + name})
                    continue
                self.keys[name] = {k: v for k, v in record.items() if k not in ("id", "key")}
                results.append({"kind": "Key", "status": "migrated",
                                "resourceUrl": "keys/platform/" + name})
            return 200, {"results": results}

        self.stub.route("POST", "/v1/admin/config/file/migrate")(_migrate)


class ApplyTestCase(unittest.TestCase):
    def setUp(self):
        self.stub = StubCore()
        self.addCleanup(self.stub.close)
        self.client = CoreClient(self.stub.base_url, "Authorization", "Bearer test")
        self._temp_dir = tempfile.TemporaryDirectory()
        self.addCleanup(self._temp_dir.cleanup)

    def _plan_file(self, document, name="plan.json"):
        path = os.path.join(self._temp_dir.name, name)
        with open(path, "w", encoding="utf-8") as stream:
            json.dump(document, stream)
        return path

    def _file_config(self, document):
        path = os.path.join(self._temp_dir.name, "aidial.config.json")
        with open(path, "w", encoding="utf-8") as stream:
            json.dump(document, stream)
        return path

    def _args(self, plan_path, file_config=None, dry_run=False, report_out=None):
        class Args:
            pass
        args = Args()
        args.out = plan_path
        args.file_config = file_config
        args.dry_run = dry_run
        args.report_out = report_out
        return args

    def _run(self, plan_path, file_config=None, dry_run=False, report_out=None):
        return apply_module.run(self.client, self._args(plan_path, file_config, dry_run, report_out))

    def _read_report(self, path):
        with open(path, "r", encoding="utf-8") as stream:
            return json.load(stream)

    def _write_calls(self):
        return [r for r in self.stub.requests if r.method in ("PUT", "POST")]

    @staticmethod
    def _entry(name, source, status, record, target=None, observed_binding=None,
               observed_policy=None, reason=None, name_occupied=None):
        return {
            "keyId": "keys/platform/" + name, "source": source, "name": name, "status": status,
            "observedRecord": record, "observedBinding": observed_binding,
            "observedPolicy": observed_policy, "nameOccupied": name_occupied,
            "target": target, "reason": reason, "warnings": [],
        }

    @staticmethod
    def _target(name, project, day=10, month=200, copy_counters=False):
        return {"policyPath": "%s/key-%s" % (project, name), "costObject": project,
                "day": day, "month": month, "priority": 100, "copyCounters": copy_counters}

    @staticmethod
    def _plan(entries):
        counts = {}
        for entry in entries:
            counts[entry["status"]] = counts.get(entry["status"], 0) + 1
        return {"version": "1.0.0", "generatedAt": "2026-12-08T00:00:00+00:00",
                "baseUrl": "http://core", "fileConfig": None, "counts": counts, "entries": entries}


class WriteTest(ApplyTestCase):
    def test_bind_writes_policy_then_key_and_is_idempotent(self):
        core = FakeCore(self.stub, roles={"r": {"costLimit": {"day": 10, "month": 200}}},
                        keys={"k": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"},
                            target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path))

        policy_put = self.stub.requests_for("PUT", "/v1/policies/platform/P/key-k")
        self.assertEqual(1, len(policy_put))
        body = policy_put[0].json()
        self.assertEqual("budget", body["kind"])
        self.assertEqual("cost", body["quantity"])
        self.assertNotIn("subject", body)
        self.assertEqual({"day": 10, "month": 200}, body["cost"])

        key_put = self.stub.requests_for("PUT", "/v1/keys/platform/k")
        self.assertEqual(1, len(key_put))
        sent = key_put[0].json()
        self.assertEqual({"project": "P", "role": "r",
                          "budget": {"policy": "P/key-k", "costObject": "P"}}, sent)
        self.assertNotIn("key", sent)
        self.assertNotIn("id", sent)

        # second apply of the same plan: the live key now equals the target — no writes
        self.stub.requests.clear()
        self.assertEqual(0, self._run(path))
        self.assertEqual([], self._write_calls())

    def test_key_put_body_drops_the_read_envelope(self):
        # E1: Core's key GET (projectItem) adds name and status:"valid"; Key has neither field, so
        # echoing them in the bind PUT body gets 400 "unrecognized field". The body apply writes must
        # never carry them, even when the plan's observed record still holds them.
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        observed = {"name": "keys/platform/k", "status": "valid", "project": "P", "role": "r"}
        entry = self._entry("k", "api", "bind", observed, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path))

        sent = self.stub.requests_for("PUT", "/v1/keys/platform/k")[0].json()
        self.assertNotIn("name", sent)
        self.assertNotIn("status", sent)
        self.assertEqual({"project": "P", "role": "r", "budget": {"policy": "P/key-k", "costObject": "P"}}, sent)

    def test_policy_put_before_key_put(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self._run(path)

        order = [r.path for r in self._write_calls()]
        self.assertEqual(["/v1/policies/platform/P/key-k", "/v1/keys/platform/k"], order)

    def test_copy_counters_only_where_plan_says(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"},
                            target=self._target("k", "P", copy_counters=True))
        path = self._plan_file(self._plan([entry]))

        self._run(path)

        self.assertEqual("true", self.stub.requests_for("PUT", "/v1/keys/platform/k")[0].query.get("copyCounters"))

    def test_already_bound_entry_writes_nothing(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r",
                                               "budget": {"policy": "P/key-k", "costObject": "P"}}})
        entry = self._entry("k", "api", "already-bound", {"project": "P", "role": "r"},
                            observed_binding={"policy": "P/key-k", "costObject": "P"})
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path))
        self.assertEqual([], self._write_calls())

    def test_unproposed_entry_is_skipped(self):
        entry = self._entry("k", "api", "unproposed", {"project": "P", "role": "r"}, reason="no cost ceiling")
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path))
        self.assertEqual([], self._write_calls())


class FileKeyApplyTest(ApplyTestCase):
    def _file_scenario(self, with_id=True):
        secret = "file-secret"
        record = {"project": "acme", "role": "apps"}
        if with_id:
            record["id"] = "keys/platform/acme-file"
        name = "acme-file" if with_id else plan_module.derive_hash_name(secret, "acme")
        file_config = self._file_config({"keys": {secret: record}, "roles": {}})
        core = FakeCore(self.stub, roles={"apps": {"costLimit": {"day": 10, "month": 200}}}, keys={})
        core.file_keys = {secret: record}
        core.add_file_keys_route()
        entry = self._entry(name, "file", "move", {"project": "acme", "role": "apps"},
                            target=self._target(name, "acme"), name_occupied=False)
        path = self._plan_file(self._plan([entry]))
        return path, file_config, core, name

    def test_move_calls_migrate_once_then_binds(self):
        path, file_config, core, name = self._file_scenario(with_id=True)

        self.assertEqual(0, self._run(path, file_config=file_config))

        migrate = self.stub.requests_for("POST", "/v1/admin/config/file/migrate")
        self.assertEqual(1, len(migrate))
        self.assertEqual({"types": ["keys"]}, migrate[0].json())
        key_put = self.stub.requests_for("PUT", "/v1/keys/platform/" + name)
        self.assertEqual(1, len(key_put))
        self.assertEqual("acme", key_put[0].json()["project"])
        self.assertEqual("acme/key-acme-file", key_put[0].json()["budget"]["policy"])
        self.assertNotIn("key", key_put[0].json())

    def test_id_less_move_lands_at_derived_name(self):
        path, file_config, core, name = self._file_scenario(with_id=False)
        derived = plan_module.derive_hash_name("file-secret", "acme")

        self.assertEqual(0, self._run(path, file_config=file_config))

        self.assertEqual(derived, name)
        self.assertEqual(1, len(self.stub.requests_for("PUT", "/v1/keys/platform/" + derived)))

    def test_second_apply_of_a_file_move_writes_nothing(self):
        # D10: a re-run on a migrated deployment writes nothing money-plane — the moved blob key is
        # bound at the target, so the entry is already-bound and no policy or key PUT happens. The
        # one migrate POST still fires (the plan holds file entries) and is idempotent server-side.
        path, file_config, core, name = self._file_scenario(with_id=True)
        self.assertEqual(0, self._run(path, file_config=file_config))

        self.stub.requests.clear()
        self.assertEqual(0, self._run(path, file_config=file_config))

        self.assertEqual([], [r for r in self.stub.requests if r.method == "PUT"])
        migrate = self.stub.requests_for("POST", "/v1/admin/config/file/migrate")
        self.assertEqual(1, len(migrate))

    def test_moved_file_key_kept_unbound_by_plan_is_bound_on_apply(self):
        # the plan saw the file key; the move is a no-op (blob already holds it), but the key is
        # unbound, so apply must still write it at the derived/declared name
        path, file_config, core, name = self._file_scenario(with_id=True)
        core.keys[name] = {"project": "acme", "role": "apps"}  # moved, but unbound
        core.migrate_skip_secrets.add("file-secret")

        self.assertEqual(0, self._run(path, file_config=file_config))
        self.assertEqual(1, len(self.stub.requests_for("PUT", "/v1/keys/platform/" + name)))

    def test_bind_entry_does_not_call_migrate_for_api_only_plan(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self._run(path)

        self.assertEqual([], self.stub.requests_for("POST", "/v1/admin/config/file/migrate"))

    def test_file_entry_without_file_config_refuses_the_run(self):
        entry = self._entry("acme-file", "file", "move", {"project": "acme", "role": "apps"},
                            target=self._target("acme-file", "acme"))
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(1, self._run(path, file_config=None))
        self.assertEqual([], self._write_calls())

    def test_key_missing_after_migrate_fails_with_hand_path(self):
        # the plan said the name was free (a move), but by apply time the secret already lives under
        # an unrelated blob name: the endpoint skips it, so no key appears at the expected name
        secret = "file-secret"
        record = {"id": "keys/platform/acme-file", "project": "acme", "role": "apps"}
        file_config = self._file_config({"keys": {secret: record}})
        core = FakeCore(self.stub, roles={"apps": {"costLimit": {"day": 10, "month": 200}}},
                        keys={}, file_keys={secret: record})
        core.add_file_keys_route()
        core.migrate_skip_secrets.add(secret)
        entry = self._entry("acme-file", "file", "move", {"project": "acme", "role": "apps"},
                            target=self._target("acme-file", "acme"), name_occupied=False)
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(1, self._run(path, file_config=file_config))
        self.assertEqual([], self.stub.requests_for("PUT", "/v1/keys/platform/acme-file"))


class PreconditionTest(ApplyTestCase):
    def _api_bind(self, live_key, observed_record, observed_binding=None, observed_policy=None):
        core = FakeCore(self.stub, keys={"k": live_key})
        entry = self._entry("k", "api", "bind", observed_record,
                            target=self._target("k", "P"), observed_binding=observed_binding,
                            observed_policy=observed_policy)
        return self._plan_file(self._plan([entry]))

    def test_binding_drifted_refuses_entry(self):
        path = self._api_bind({"project": "P", "role": "r", "budget": {"policy": "OTHER/x", "costObject": "P"}},
                              {"project": "P", "role": "r"})

        self.assertEqual(1, self._run(path))
        self.assertEqual([], self.stub.requests_for("PUT", "/v1/keys/platform/k"))

    def test_project_or_roles_drifted_refuses_entry(self):
        path = self._api_bind({"project": "Q", "role": "r"}, {"project": "P", "role": "r"})

        self.assertEqual(1, self._run(path))
        self.assertEqual([], self.stub.requests_for("PUT", "/v1/keys/platform/k"))

    def test_policy_path_taken_since_plan_refuses_entry(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        core.policies["P/key-k"] = {"kind": "budget", "quantity": "cost", "priority": 1,
                                    "object": "*", "per": ["subject"], "cost": {"day": 1, "month": 1}}
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"},
                            target=self._target("k", "P"), observed_policy=None)
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(1, self._run(path))
        self.assertEqual([], self.stub.requests_for("PUT", "/v1/policies/platform/P/key-k"))

    def test_policy_content_moved_refuses_entry(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        core.policies["P/key-k"] = {"kind": "budget", "quantity": "cost", "priority": 999,
                                    "object": "*", "per": ["subject"], "cost": {"day": 1, "month": 1}}
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"},
                            target=self._target("k", "P"),
                            observed_policy={"kind": "budget", "quantity": "cost", "priority": 100,
                                             "object": "*", "per": ["subject"], "cost": {"day": 10, "month": 200}})
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(1, self._run(path))
        self.assertEqual([], self.stub.requests_for("PUT", "/v1/policies/platform/P/key-k"))

    def test_no_write_for_any_entry_when_one_drifts(self):
        core = FakeCore(self.stub, keys={"a": {"project": "P", "role": "r", "budget": {"policy": "X/y", "costObject": "P"}},
                                         "b": {"project": "P", "role": "r"}})
        entry_a = self._entry("a", "api", "bind", {"project": "P", "role": "r"}, target=self._target("a", "P"))
        entry_b = self._entry("b", "api", "bind", {"project": "P", "role": "r"}, target=self._target("b", "P"))
        path = self._plan_file(self._plan([entry_a, entry_b]))

        self.assertEqual(1, self._run(path))
        # only entry b's policy/key writes happen; entry a is refused
        self.assertEqual([], self.stub.requests_for("PUT", "/v1/keys/platform/a"))
        self.assertEqual(1, len(self.stub.requests_for("PUT", "/v1/keys/platform/b")))


class WholeRunRefusalTest(ApplyTestCase):
    def test_amount_not_positive_refuses_run(self):
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"},
                            target=self._target("k", "P", day=0))
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(1, self._run(path))
        self.assertEqual([], self._write_calls())

    def test_unknown_field_refuses_run(self):
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        entry["surprise"] = True
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(1, self._run(path))
        self.assertEqual([], self._write_calls())

    def test_bad_policy_path_refuses_run(self):
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"},
                            target=self._target("k", "P"))
        entry["target"]["policyPath"] = "a/b/c"
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(1, self._run(path))
        self.assertEqual([], self._write_calls())

    def test_file_config_with_non_object_keys_refuses_run_cleanly(self):
        # R1: a --file-config whose 'keys' is not an object is refused like any other malformed input
        # (error + exit 1), never a raw ValueError traceback
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))
        bad_config = os.path.join(self._temp_dir.name, "bad-config.json")
        with open(bad_config, "w", encoding="utf-8") as stream:
            json.dump({"keys": ["not", "a", "map"]}, stream)

        self.assertEqual(1, self._run(path, file_config=bad_config))
        self.assertEqual([], self._write_calls())


class FailureTest(ApplyTestCase):
    def test_one_failure_does_not_stop_the_run_and_exits_1(self):
        core = FakeCore(self.stub, keys={"a": {"project": "P", "role": "r"},
                                         "b": {"project": "P", "role": "r"}})
        core.refuse_key_put["b"] = (422, "Policy 'P/key-b' pins a subject")

        entry_a = self._entry("a", "api", "bind", {"project": "P", "role": "r"}, target=self._target("a", "P"))
        entry_b = self._entry("b", "api", "bind", {"project": "P", "role": "r"}, target=self._target("b", "P"))
        path = self._plan_file(self._plan([entry_a, entry_b]))

        self.assertEqual(1, self._run(path))
        # a still bound
        self.assertEqual(1, len(self.stub.requests_for("PUT", "/v1/keys/platform/a")))


class DryRunTest(ApplyTestCase):
    def test_dry_run_writes_nothing(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path, dry_run=True))
        self.assertEqual([], self._write_calls())

    def test_dry_run_projected_bound_key_is_not_reported_unbound(self):
        # no write lands on a dry-run, so the closing listing must honour the projection the same way
        # the file side does: a live key the run would bind projects already-bound in the summary and
        # is not also named unbound (the two halves of the closing report agree).
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path, dry_run=True))

        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("already-bound", report["entries"][0]["outcome"])
        self.assertEqual("ok", report["unboundKeysStatus"])
        self.assertNotIn("keys/platform/k", {item["keyId"] for item in report["unboundKeys"]})


class RunReportTest(ApplyTestCase):
    def _bind(self, core_keys, copy_counters=False):
        core = FakeCore(self.stub, keys=core_keys)
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"},
                            target=self._target("k", "P", copy_counters=copy_counters))
        path = self._plan_file(self._plan([entry]))
        return core, path

    def test_default_report_sits_beside_the_plan(self):
        core, path = self._bind({"k": {"project": "P", "role": "r"}})

        self.assertEqual(0, self._run(path))

        self.assertEqual(apply_module.report_path_for(path), path.replace(".json", "-report.json"))
        report = self._read_report(apply_module.report_path_for(path))
        self.assertIn("run", report)

    def test_report_out_overrides_the_default(self):
        core, path = self._bind({"k": {"project": "P", "role": "r"}})
        custom = os.path.join(self._temp_dir.name, "custom-report.json")

        self.assertEqual(0, self._run(path, report_out=custom))

        self.assertTrue(os.path.exists(custom))
        self.assertFalse(os.path.exists(apply_module.report_path_for(path)))

    def test_run_context_fields(self):
        core, path = self._bind({"k": {"project": "P", "role": "r"}})

        self._run(path)

        report = self._read_report(apply_module.report_path_for(path))
        run = report["run"]
        self.assertEqual(apply_module.__version__, run["toolVersion"])
        self.assertEqual(self.stub.base_url, run["baseUrl"])
        self.assertEqual(path, run["planPath"])
        with open(path, "rb") as stream:
            digest = hashlib.sha256(stream.read()).hexdigest()
        self.assertEqual(digest, run["planSha256"])
        self.assertFalse(run["dryRun"])
        # a UTC ISO-8601 timestamp
        datetime.datetime.fromisoformat(run["startedAt"])

    def test_bound_row_carries_target_fields(self):
        core, path = self._bind({"k": {"project": "P", "role": "r"}}, copy_counters=True)

        self._run(path)

        report = self._read_report(apply_module.report_path_for(path))
        row = report["entries"][0]
        self.assertEqual("keys/platform/k", row["keyId"])
        self.assertEqual("api", row["source"])
        self.assertEqual("k", row["name"])
        self.assertEqual("bound", row["outcome"])
        self.assertEqual("P/key-k", row["policyPath"])
        self.assertEqual("P", row["costObject"])
        self.assertTrue(row["copyCounters"])

    def test_already_bound_and_skipped_rows(self):
        entry_a = self._entry("a", "api", "already-bound", {"project": "P", "role": "r"},
                              observed_binding={"policy": "P/key-a", "costObject": "P"})
        entry_b = self._entry("b", "api", "unproposed", {"project": "P", "role": "r"}, reason="no cost ceiling")
        core = FakeCore(self.stub, keys={"a": {"project": "P", "role": "r",
                                               "budget": {"policy": "P/key-a", "costObject": "P"}}})
        path = self._plan_file(self._plan([entry_a, entry_b]))

        self.assertEqual(0, self._run(path))

        report = self._read_report(apply_module.report_path_for(path))
        rows = {row["name"]: row for row in report["entries"]}
        self.assertEqual("already-bound", rows["a"]["outcome"])
        self.assertEqual("skipped", rows["b"]["outcome"])
        self.assertEqual("no cost ceiling", rows["b"]["reason"])

    def test_failed_row_carries_the_message_verbatim(self):
        core = FakeCore(self.stub, keys={"a": {"project": "P", "role": "r"},
                                         "b": {"project": "P", "role": "r"}})
        core.refuse_key_put["b"] = (422, "Policy 'P/key-b' pins a subject")
        entry_a = self._entry("a", "api", "bind", {"project": "P", "role": "r"}, target=self._target("a", "P"))
        entry_b = self._entry("b", "api", "bind", {"project": "P", "role": "r"}, target=self._target("b", "P"))
        path = self._plan_file(self._plan([entry_a, entry_b]))

        self.assertEqual(1, self._run(path))

        report = self._read_report(apply_module.report_path_for(path))
        rows = {row["name"]: row for row in report["entries"]}
        self.assertEqual("failed", rows["b"]["outcome"])
        self.assertEqual("Policy 'P/key-b' pins a subject", rows["b"]["reason"])
        self.assertEqual(1, report["exitStatus"])

    def test_dry_run_report_is_marked(self):
        core, path = self._bind({"k": {"project": "P", "role": "r"}})

        self._run(path, dry_run=True)

        report = self._read_report(apply_module.report_path_for(path))
        self.assertTrue(report["run"]["dryRun"])

    def test_report_is_secret_free(self):
        core, path = self._bind({"k": {"project": "P", "role": "r"}})

        self._run(path)

        serialized = json.dumps(self._read_report(apply_module.report_path_for(path)))
        self.assertNotIn("Bearer", serialized)
        self.assertNotIn("secret", serialized)

    def test_closing_unbound_section_lists_unbound_keys(self):
        # one bound key and one key left unbound in the deployment
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"},
                                         "other": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self._run(path)

        report = self._read_report(apply_module.report_path_for(path))
        unbound = {item["keyId"]: item["source"] for item in report["unboundKeys"]}
        self.assertIn("keys/platform/other", unbound)
        self.assertEqual("api", unbound["keys/platform/other"])
        self.assertNotIn("keys/platform/k", unbound)

    def test_unwritable_report_says_so_and_exits_1(self):
        core, path = self._bind({"k": {"project": "P", "role": "r"}})
        bad = os.path.join(self._temp_dir.name, "no-such-dir", "report.json")

        self.assertEqual(1, self._run(path, report_out=bad))


class MigrateFailureTest(ApplyTestCase):
    """B1: a failing migrate call marks the file entries failed and the run continues (D10, D15)."""

    def _file_plan(self, name="acme-file"):
        secret = "file-secret"
        record = {"id": "keys/platform/acme-file", "project": "acme", "role": "apps"}
        file_config = self._file_config({"keys": {secret: record}})
        core = FakeCore(self.stub, roles={"apps": {"costLimit": {"day": 10, "month": 200}}},
                        keys={}, file_keys={secret: record})
        core.add_file_keys_route()
        entry = self._entry(name, "file", "move", {"project": "acme", "role": "apps"},
                            target=self._target(name, "acme"), name_occupied=False)
        path = self._plan_file(self._plan([entry]))
        return path, file_config, core

    def test_migrate_500_fails_the_file_entry_verbatim_and_reports(self):
        path, file_config, core = self._file_plan()
        core.migrate_refusal = (500, "the endpoint failed to read the file")

        self.assertEqual(1, self._run(path, file_config=file_config))

        report = self._read_report(apply_module.report_path_for(path))
        row = report["entries"][0]
        self.assertEqual("failed", row["outcome"])
        self.assertEqual("the endpoint failed to read the file", row["reason"])
        self.assertEqual(1, report["exitStatus"])
        # the run reached the closing section rather than crashing before the report
        self.assertIn("unboundKeys", report)
        self.assertEqual([], self.stub.requests_for("PUT", "/v1/keys/platform/acme-file"))

    def test_migrate_network_failure_fails_the_entry_and_reports(self):
        # a network error is not a Core answer: drive it with a client whose migrate never connects
        path, file_config, core = self._file_plan()

        class OfflineClient:
            base_url = None

            def __getattr__(self, name):
                def call(*args, **kwargs):
                    raise api.NetworkError("connection refused")
                return call

        OfflineClient.base_url = self.stub.base_url
        report_out = os.path.join(self._temp_dir.name, "offline-report.json")
        exit_code = apply_module.run(OfflineClient(), self._args(path, file_config=file_config,
                                                                report_out=report_out))
        self.assertEqual(1, exit_code)
        report = self._read_report(report_out)
        row = report["entries"][0]
        self.assertEqual("failed", row["outcome"])
        self.assertEqual("connection refused", row["reason"])
        self.assertEqual(1, report["exitStatus"])


class BindEvaluationTest(ApplyTestCase):
    """H2: a file ``bind`` whose occupant holds the plan's observed binding is written, not refused."""

    def _file_bind(self, occupant_binding):
        secret = "file-secret"
        record = {"id": "keys/platform/acme-file", "project": "acme", "role": "apps"}
        file_config = self._file_config({"keys": {secret: record}})
        core = FakeCore(self.stub, roles={"apps": {"costLimit": {"day": 10, "month": 200}}},
                        keys={"acme-file": dict({"project": "acme", "role": "apps"},
                                                **({"budget": occupant_binding} if occupant_binding else {}))})
        core.add_file_keys_route()  # a file entry makes apply call migrate once
        entry = self._entry("acme-file", "file", "bind", {"project": "acme", "role": "apps"},
                            target=self._target("acme-file", "acme"), name_occupied=True,
                            observed_binding=occupant_binding)
        path = self._plan_file(self._plan([entry]))
        return path, file_config, core

    def test_occupant_bound_to_observed_binding_is_rebound_to_target(self):
        # plan.py emits this: the occupant holds another policy, recorded as observedBinding; live
        # matches the plan, so apply must write the target, not refuse it (H2)
        observed = {"policy": "acme/other-policy", "costObject": "acme"}
        path, file_config, core = self._file_bind(observed)

        self.assertEqual(0, self._run(path, file_config=file_config))

        key_put = self.stub.requests_for("PUT", "/v1/keys/platform/acme-file")
        self.assertEqual(1, len(key_put))
        self.assertEqual("acme/key-acme-file", key_put[0].json()["budget"]["policy"])

    def test_occupant_binding_moved_since_plan_is_refused(self):
        observed = {"policy": "acme/other-policy", "costObject": "acme"}
        path, file_config, core = self._file_bind(observed)
        core.keys["acme-file"]["budget"] = {"policy": "acme/moved-elsewhere", "costObject": "acme"}

        self.assertEqual(1, self._run(path, file_config=file_config))
        self.assertEqual([], self.stub.requests_for("PUT", "/v1/keys/platform/acme-file"))


class RebindTest(ApplyTestCase):
    """H3: an already-bound entry carrying a hand-edited target performs the rebind (D12)."""

    def test_hand_edited_target_rebinds_an_already_bound_key(self):
        observed = {"policy": "P/key-k", "costObject": "P"}
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r", "budget": observed}})
        target = {"policyPath": "P/key-k-new", "costObject": "P", "day": 5, "month": 50,
                  "priority": 100, "copyCounters": False}
        entry = self._entry("k", "api", "already-bound", {"project": "P", "role": "r"},
                            observed_binding=observed, target=target)
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path))

        # the new policy is written, then the key re-pointed at it
        self.assertEqual(1, len(self.stub.requests_for("PUT", "/v1/policies/platform/P/key-k-new")))
        key_put = self.stub.requests_for("PUT", "/v1/keys/platform/k")
        self.assertEqual(1, len(key_put))
        self.assertEqual("P/key-k-new", key_put[0].json()["budget"]["policy"])
        # the observed record was echoed whole
        self.assertEqual("P", key_put[0].json()["project"])

        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("bound", report["entries"][0]["outcome"])
        self.assertEqual("P/key-k-new", report["entries"][0]["policyPath"])

    def test_already_bound_without_a_target_writes_nothing(self):
        observed = {"policy": "P/key-k", "costObject": "P"}
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r", "budget": observed}})
        entry = self._entry("k", "api", "already-bound", {"project": "P", "role": "r"},
                            observed_binding=observed)
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path))
        self.assertEqual([], self._write_calls())

    def test_rebind_target_path_taken_refuses_the_entry(self):
        observed = {"policy": "P/key-k", "costObject": "P"}
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r", "budget": observed}})
        core.policies["P/key-k-new"] = {"kind": "budget", "quantity": "cost", "priority": 1,
                                        "object": "*", "per": ["subject"], "cost": {"day": 1}}
        target = {"policyPath": "P/key-k-new", "costObject": "P", "day": 5, "month": 50,
                  "priority": 100, "copyCounters": False}
        entry = self._entry("k", "api", "already-bound", {"project": "P", "role": "r"},
                            observed_binding=observed, target=target)
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(1, self._run(path))
        self.assertEqual([], self.stub.requests_for("PUT", "/v1/keys/platform/k"))

    def test_rebind_without_an_observed_record_echoes_the_live_record(self):
        # a hand-added rebind the plan carries no key observation for: apply reads the live record
        # and echoes it whole (D9, D12)
        observed = {"policy": "P/key-k", "costObject": "P"}
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r", "budget": observed,
                                               "secured": True}})
        target = {"policyPath": "P/key-k-new", "costObject": "P", "day": 5, "month": 50,
                  "priority": 100, "copyCounters": False}
        entry = self._entry("k", "api", "already-bound", None,
                            observed_binding=observed, target=target)
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path))

        body = self.stub.requests_for("PUT", "/v1/keys/platform/k")[0].json()
        self.assertEqual("P", body["project"])
        self.assertTrue(body["secured"])  # the whole readable record, not just the budget
        self.assertEqual("P/key-k-new", body["budget"]["policy"])


class ReadFailureTest(ApplyTestCase):
    """H5: a non-404 ApiError on a read fails that entry with the verbatim body, not a crash."""

    def test_key_read_500_fails_the_entry_verbatim(self):
        core = FakeCore(self.stub, keys={"a": {"project": "P", "role": "r"},
                                         "b": {"project": "P", "role": "r"}})
        core.refuse_key_get["b"] = (500, "internal error")
        entry_a = self._entry("a", "api", "bind", {"project": "P", "role": "r"}, target=self._target("a", "P"))
        entry_b = self._entry("b", "api", "bind", {"project": "P", "role": "r"}, target=self._target("b", "P"))
        path = self._plan_file(self._plan([entry_a, entry_b]))

        self.assertEqual(1, self._run(path))

        report = self._read_report(apply_module.report_path_for(path))
        rows = {row["name"]: row for row in report["entries"]}
        self.assertEqual("failed", rows["b"]["outcome"])
        self.assertEqual("internal error", rows["b"]["reason"])
        # a still bound: one failure does not stop the run
        self.assertEqual(1, len(self.stub.requests_for("PUT", "/v1/keys/platform/a")))

    def test_policy_read_403_fails_the_entry_verbatim(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        core.refuse_policy_get["P/key-k"] = (403, "no access to this policy")
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(1, self._run(path))

        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("failed", report["entries"][0]["outcome"])
        self.assertEqual("no access to this policy", report["entries"][0]["reason"])
        self.assertEqual([], self.stub.requests_for("PUT", "/v1/keys/platform/k"))


class UnboundListingTest(ApplyTestCase):
    """H4 / M6 / M7: the closing unbound-key report (D11)."""

    def _bind_one(self, extra_keys=None, file_entries=None, file_keys=None, file_config=None):
        keys = {"k": {"project": "P", "role": "r"}}
        keys.update(extra_keys or {})
        core = FakeCore(self.stub, keys=keys)
        entries = [self._entry("k", "api", "bind", {"project": "P", "role": "r"},
                               target=self._target("k", "P"))]
        entries += file_entries or []
        path = self._plan_file(self._plan(entries))
        return core, path

    def test_failed_listing_reports_unavailable_not_zero(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        core.fail_listing = (500, "listing down")
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path))

        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("unavailable", report["unboundKeysStatus"])
        self.assertEqual([], report["unboundKeys"])

    def test_failed_key_read_reports_unavailable(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        core.refuse_key_get["k"] = (500, "cannot read key")
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self._run(path)

        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("unavailable", report["unboundKeysStatus"])

    def test_clean_listing_reports_ok(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self._run(path)

        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("ok", report["unboundKeysStatus"])
        self.assertEqual([], report["unboundKeys"])

    def test_file_side_enumerates_the_current_config_not_only_the_plan(self):
        # M7: a key added to --file-config after the plan is reported (D11)
        secret = "added-secret"
        record = {"project": "acme", "role": "apps"}
        file_config = self._file_config({"keys": {secret: record}})
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self._run(path, file_config=file_config)

        report = self._read_report(apply_module.report_path_for(path))
        derived = plan_module.derive_hash_name(secret, "acme")
        unbound = {item["keyId"]: item["source"] for item in report["unboundKeys"]}
        self.assertIn("keys/platform/" + derived, unbound)
        self.assertEqual("file", unbound["keys/platform/" + derived])

    def test_bound_file_key_is_not_reported_unbound(self):
        # M6: a moved-and-bound file key is not listed though the file still declares it
        secret = "file-secret"
        record = {"id": "keys/platform/acme-file", "project": "acme", "role": "apps"}
        file_config = self._file_config({"keys": {secret: record}})
        core = FakeCore(self.stub, keys={"acme-file": {"project": "acme", "role": "apps"}})
        core.file_keys = {secret: record}
        core.add_file_keys_route()
        # a fresh move: the endpoint lands the file key, apply binds it at the name
        entry = self._entry("acme-file", "file", "move", {"project": "acme", "role": "apps"},
                            target=self._target("acme-file", "acme"), name_occupied=False)
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path, file_config=file_config))

        report = self._read_report(apply_module.report_path_for(path))
        unbound = {item["keyId"] for item in report["unboundKeys"]}
        self.assertNotIn("keys/platform/acme-file", unbound)
        self.assertEqual("ok", report["unboundKeysStatus"])


if __name__ == "__main__":
    unittest.main()
