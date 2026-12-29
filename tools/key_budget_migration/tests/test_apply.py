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
import urllib.parse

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
        # D9's two-pass reality: while the file still declares an id, a key PUT at the name that id
        # resolves to is refused 409 (KeyValidator.validateIdNotHeldByFileKey) until a full config
        # rebuild releases it. `ids_held_by_file_keys` are the names whose ids are still held;
        # `simulate_rebuild` clears them, as a Core restart or a periodic reload does.
        self.ids_held_by_file_keys = set()
        self.rebuilds = 0
        stub.route_prefix("GET", "/v1/metadata/keys/platform/", self._listing)
        stub.route_prefix("GET", "/v1/keys/platform/", self._get_key)
        stub.route_prefix("PUT", "/v1/keys/platform/", self._put_key)
        stub.route_prefix("GET", "/v1/policies/platform/", self._get_policy)
        stub.route_prefix("PUT", "/v1/policies/platform/", self._put_policy)
        stub.route_prefix("GET", "/v1/roles/platform/", self._get_role)

    def simulate_rebuild(self):
        """A full config rebuild: the released ids are no longer held by the file config (D9)."""
        self.rebuilds += 1
        self.ids_held_by_file_keys.clear()

    @staticmethod
    def _name(request, prefix):
        # Core's admin paths are percent-encoded (UrlUtil.encodePath per segment), and the stores are
        # keyed by the decoded name — the same name the plan resolves and the tool sends back through
        # api.encode_path. Decoding here keeps the stub faithful for a bracket-named key (F1).
        return urllib.parse.unquote(request.path[len(prefix):])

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
        if name in self.ids_held_by_file_keys:
            # Core's verbatim refusal: the file entry still declares this key's id (D9)
            return 409, ("Key id 'keys/platform/%s' is held by a key of the file config" % name)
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
                # Core builds the row's resourceUrl through UrlUtil.encodePath (F1): a percent-
                # encoded path segment, not the raw name. The stub must encode like Core or the unit
                # suite cannot see an encoding defect in the tool's correlation.
                resource_url = "keys/platform/" + api.encode_path(name)
                if name in self.keys or secret in self.migrate_skip_secrets:
                    results.append({"kind": "Key", "status": "skipped", "reason": "already in blob",
                                    "resourceUrl": resource_url})
                    continue
                self.keys[name] = {k: v for k, v in record.items() if k not in ("id", "key")}
                results.append({"kind": "Key", "status": "migrated",
                                "resourceUrl": resource_url})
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

    def _args(self, plan_path, file_config=None, dry_run=False, report_out=None,
              allow_base_url_mismatch=False):
        class Args:
            pass
        args = Args()
        args.out = plan_path
        args.file_config = file_config
        args.dry_run = dry_run
        args.report_out = report_out
        args.allow_base_url_mismatch = allow_base_url_mismatch
        return args

    def _run(self, plan_path, file_config=None, dry_run=False, report_out=None,
             allow_base_url_mismatch=False):
        return apply_module.run(self.client, self._args(plan_path, file_config, dry_run, report_out,
                                                        allow_base_url_mismatch))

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
    def _plan(entries, base_url=None):
        counts = {}
        for entry in entries:
            counts[entry["status"]] = counts.get(entry["status"], 0) + 1
        return {"version": "1.0.0", "generatedAt": "2026-12-08T00:00:00+00:00",
                "baseUrl": base_url, "fileConfig": None, "counts": counts, "entries": entries}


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
        core = FakeCore(self.stub, keys={})  # an empty listing: nothing unbound remains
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

    def test_id_less_move_calls_migrate_once_then_binds(self):
        # an id-less file key is bound on the FIRST pass: nothing holds its derived hash name, so the
        # bind is not refused (the id-bearing two-pass case is below)
        path, file_config, core, name = self._file_scenario(with_id=False)

        self.assertEqual(0, self._run(path, file_config=file_config))

        migrate = self.stub.requests_for("POST", "/v1/admin/config/file/migrate")
        self.assertEqual(1, len(migrate))
        self.assertEqual({"types": ["keys"]}, migrate[0].json())
        key_put = self.stub.requests_for("PUT", "/v1/keys/platform/" + name)
        self.assertEqual(1, len(key_put))
        self.assertEqual("acme", key_put[0].json()["project"])
        self.assertEqual("acme/key-" + name, key_put[0].json()["budget"]["policy"])
        self.assertNotIn("key", key_put[0].json())

    def test_id_bearing_move_binds_on_the_second_pass_after_a_rebuild(self):
        # D9's two-pass correction, as the e2e harness asserts it (step4/step5): the first apply
        # attempts the id-bearing file key's bind, Core refuses it 409 while the file entry still
        # holds the id, so the run exits 1 and the report names exactly that remaining key; a full
        # rebuild releases the id and the second apply binds it.
        #
        # The second pass is a RE-PLAN (design D9: the recovery after a partial first pass is re-plan
        # then re-apply; a same-plan re-apply is harmless but binds nothing new, because the first
        # pass wrote the policy at a path the plan had observed empty, so that entry dies at the
        # precondition as drift). e2e step5 does build_plan + write_plan, and the runbook carries the
        # same sequence.
        path, file_config, core, name = self._file_scenario(with_id=True)
        core.ids_held_by_file_keys.add(name)

        self.assertEqual(1, self._run(path, file_config=file_config))

        report = self._read_report(apply_module.report_path_for(path))
        row = report["entries"][0]
        self.assertEqual("failed", row["outcome"])
        self.assertIn("held by a key of the file config", row["reason"])
        self.assertEqual(1, report["exitStatus"])
        # the bind was attempted and Core refused it — the key is not bound after the first pass
        attempted = self.stub.requests_for("PUT", "/v1/keys/platform/" + name)
        self.assertEqual(1, len(attempted))
        self.assertNotIn("budget", core.keys.get(name, {}))
        # the migrate call did happen (the move is a real pending `move`), and the policy was written
        self.assertEqual(1, len(self.stub.requests_for("POST", "/v1/admin/config/file/migrate")))
        self.assertEqual(1, len(self.stub.requests_for("PUT", "/v1/policies/platform/acme/key-acme-file")))

        # a Core restart (or the periodic reload) is a full rebuild: it releases the id (D9)
        core.simulate_rebuild()
        self.stub.requests.clear()

        # the second pass: re-plan (the key is now at its resolved name, so the entry is a `bind`),
        # then apply. The re-plan overwrites the first plan deliberately — force=True, the flag the
        # CLI exposes for exactly this documented two-pass sequence.
        plan_module.write_plan(plan_module.build_plan(self.client, self.stub.base_url, file_config),
                               path, force=True)
        self.assertEqual(0, self._run(path, file_config=file_config))

        key_put = self.stub.requests_for("PUT", "/v1/keys/platform/" + name)
        self.assertEqual(1, len(key_put))
        self.assertEqual("acme/key-acme-file", key_put[0].json()["budget"]["policy"])
        second = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("bound", second["entries"][0]["outcome"])

    def test_id_bearing_move_first_pass_leaves_the_key_reported_unbound(self):
        # the first apply's report is the operator's checklist: the refused key is failed AND named
        # unbound, and the exit is 1 (not 2 — a failed entry wins), never a clean green
        path, file_config, core, name = self._file_scenario(with_id=True)
        core.ids_held_by_file_keys.add(name)

        self.assertEqual(1, self._run(path, file_config=file_config))

        report = self._read_report(apply_module.report_path_for(path))
        self.assertIn("keys/platform/" + name, {item["keyId"] for item in report["unboundKeys"]})

    def test_id_less_move_lands_at_derived_name(self):
        path, file_config, core, name = self._file_scenario(with_id=False)
        derived = plan_module.derive_hash_name("file-secret", "acme")

        self.assertEqual(0, self._run(path, file_config=file_config))

        self.assertEqual(derived, name)
        self.assertEqual(1, len(self.stub.requests_for("PUT", "/v1/keys/platform/" + derived)))

    def test_second_apply_of_a_file_move_writes_nothing(self):
        # D10: a re-run on a migrated deployment writes nothing money-plane — the moved blob key is
        # bound at the target, so the entry is already-bound and no policy or key PUT happens. No
        # migrate POST either: the migrate gate (review of #2) fires only when a planned move is
        # still pending, so a finished plan sends no request that would move keys the plan never
        # described (those added after plan, those it marked unproposed).
        path, file_config, core, name = self._file_scenario(with_id=True)
        self.assertEqual(0, self._run(path, file_config=file_config))

        self.stub.requests.clear()
        self.assertEqual(0, self._run(path, file_config=file_config))

        self.assertEqual([], [r for r in self.stub.requests if r.method == "PUT"])
        self.assertEqual([], self.stub.requests_for("POST", "/v1/admin/config/file/migrate"))

    def test_moved_file_key_kept_unbound_by_plan_is_bound_on_apply(self):
        # the plan saw the file key; the move is a no-op (blob already holds it), but the key is
        # unbound, so apply must still write it at the derived/declared name. The migrate gate
        # (review of #2) still fires: the plan's entry is a pending `do` `move`, and the endpoint's
        # "already in blob" skip for it is Core confirming the blob key, not a failure (B1) — the
        # live occupant matches the file record, so the bind proceeds.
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
        # the file side does: a live key the run would bind projects `would-bind` in the summary
        # (review of #5: not `already-bound`, which would read like a migrated deployment) and is not
        # also named unbound (the two halves of the closing report agree).
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path, dry_run=True))

        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("would-bind", report["entries"][0]["outcome"])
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


class MigrateResultTest(ApplyTestCase):
    """B1: a file ``move`` must not overwrite an unrelated key the migrate call did not land."""

    def _file_move(self, occupant=None, file_record=None, record=None):
        secret = "file-secret"
        record = record or {"project": "acme", "role": "apps"}
        file_config = self._file_config({"keys": {secret: record}})
        name = plan_module.resolved_file_key_name(record, secret)
        core = FakeCore(self.stub,
                        keys=dict({name: occupant} if occupant is not None else {}),
                        file_keys={secret: file_record if file_record is not None else record})
        core.add_file_keys_route()
        entry = self._entry(name, "file", "move", {"project": "acme", "role": "apps"},
                            target=self._target(name, "acme"), name_occupied=False)
        path = self._plan_file(self._plan([entry]))
        return path, file_config, core, name

    def test_move_onto_a_different_identity_fails_and_writes_nothing(self):
        # the reviewer's scenario: another key takes the derived name between plan and apply. Core
        # skips the move ("already in blob") and the bind would PUT the file key's project and roles
        # onto an unrelated key. The identity check (D2 amendment) refuses it.
        path, file_config, core, name = self._file_move(
            occupant={"project": "other", "roles": ["admin"]},
            file_record={"project": "acme", "role": "apps"})

        self.assertEqual(1, self._run(path, file_config=file_config))

        self.assertEqual([], self.stub.requests_for("PUT", "/v1/keys/platform/" + name))
        report = self._read_report(apply_module.report_path_for(path))
        row = report["entries"][0]
        self.assertEqual("failed", row["outcome"])
        self.assertIn("different key", row["reason"])
        # the unrelated key is untouched
        self.assertEqual({"project": "other", "roles": ["admin"]}, core.keys[name])

    def test_move_whose_row_is_refused_by_core_fails_the_entry(self):
        path, file_config, core, name = self._file_move()
        core.migrate_refusal = (200, {"results": [
            {"kind": "Key", "status": "failed", "reason": "derived blob name collides",
             "resourceUrl": "keys/platform/" + name}]})

        self.assertEqual(1, self._run(path, file_config=file_config))

        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("failed", report["entries"][0]["outcome"])
        self.assertIn("derived blob name collides", report["entries"][0]["reason"])
        self.assertEqual([], self.stub.requests_for("PUT", "/v1/keys/platform/" + name))

    def test_move_the_migrate_call_never_reported_fails_the_entry(self):
        path, file_config, core, name = self._file_move()
        # the endpoint answers 200 but reports no row: the tool cannot tell whether the move landed,
        # so it must not bind at the name
        core.stub.route("POST", "/v1/admin/config/file/migrate")(lambda r: (200, {"results": []}))

        self.assertEqual(1, self._run(path, file_config=file_config))

        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("failed", report["entries"][0]["outcome"])
        self.assertIn("did not report", report["entries"][0]["reason"])
        self.assertEqual([], self.stub.requests_for("PUT", "/v1/keys/platform/" + name))

    def test_bracket_named_file_key_binds_despite_core_encoding_the_row(self):
        # F1: Core percent-encodes the row's resourceUrl (UrlUtil.encodePath: [Playback] →
        # %5BPlayback%5D) and ENTITY_NAME_PATTERN allows brackets, so the correlation must decode the
        # row's path element before comparing — otherwise a legal bracket-named key looks unreported
        # and is failed on a migrate that succeeded server-side.
        secret = "file-secret"
        record = {"id": "keys/platform/[Playback]", "project": "acme", "role": "apps"}
        name = "[Playback]"
        file_config = self._file_config({"keys": {secret: record}})
        core = FakeCore(self.stub, roles={"apps": {"costLimit": {"day": 10, "month": 200}}},
                        keys={}, file_keys={secret: record})
        core.add_file_keys_route()
        entry = self._entry(name, "file", "move", {"project": "acme", "role": "apps"},
                            target=self._target(name, "acme"), name_occupied=False)
        path = self._plan_file(self._plan([entry]))
        # the row really is encoded: guard the fixture itself, not just the outcome
        self.assertEqual("keys/platform/%5BPlayback%5D", api.encode_path("keys/platform/" + name))

        self.assertEqual(0, self._run(path, file_config=file_config))

        put = self.stub.requests_for("PUT", "/v1/keys/platform/%5BPlayback%5D")
        self.assertEqual(1, len(put))
        self.assertEqual("acme/key-%s" % name, put[0].json()["budget"]["policy"])
        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("bound", report["entries"][0]["outcome"])

    def test_identity_check_reads_the_key_again_before_the_write(self):
        # the check is a live read at write time, not the earlier precondition read: a key that
        # appears in place of the moved one only after the migrate call is still caught
        path, file_config, core, name = self._file_move()
        original = core._get_key
        calls = {"n": 0}

        def _racing_get(request):
            if name == core._name(request, "/v1/keys/platform/"):
                calls["n"] += 1
                if calls["n"] > 1:
                    return 200, {"project": "other", "role": "apps"}
            return original(request)

        core._get_key = _racing_get
        self.stub._prefix_routes = [
            (method, prefix, _racing_get if handler == original else handler)
            for method, prefix, handler in self.stub._prefix_routes]

        self.assertEqual(1, self._run(path, file_config=file_config))
        self.assertEqual([], self.stub.requests_for("PUT", "/v1/keys/platform/" + name))


class MigrateRowNameTest(unittest.TestCase):
    """F1: the row's ``resourceUrl`` is percent-encoded like Core's ``UrlUtil.encodePath``."""

    def test_row_names_decode_like_core_url_util(self):
        # the cases UrlUtilTest pins, plus the tool's own round-trip
        cases = {
            "keys/platform/acme-file": "acme-file",
            "keys/platform/%5BPlayback%5D": "[Playback]",
            "keys/platform/acme%20app": "acme app",
            "keys/platform/%D1%84%D0%B0%D0%B9%D0%BB": "файл",
            "keys/platform/gpt-35-turbo__(%60~!@%23$%5E*-_+%5B%5D'%7C%3C%3E.%3F%22)":
                "gpt-35-turbo__(`~!@#$^*-_+[]'|<>.?\")",
        }
        for resource_url, expected in cases.items():
            with self.subTest(resource_url=resource_url):
                self.assertEqual(expected, apply_module._row_name({"resourceUrl": resource_url}))

    def test_encode_then_decode_is_the_identity(self):
        for name in ("[Playback]", "acme-file", "a b", "файл", "key-[1m]"):
            with self.subTest(name=name):
                resource_url = "keys/platform/" + api.encode_path(name)
                self.assertEqual(name, apply_module._row_name({"resourceUrl": resource_url}))

    def test_a_row_without_a_useable_resource_url_names_nothing(self):
        self.assertIsNone(apply_module._row_name({}))
        self.assertIsNone(apply_module._row_name({"resourceUrl": None}))
        self.assertIsNone(apply_module._row_name("not a row"))


class MigrateGateTest(ApplyTestCase):
    """B2: the migrate call fires only when a planned move is still pending."""

    def test_finished_file_plan_calls_no_migrate(self):
        # a plan with one already-bound file entry: nothing needs a move, so no migrate POST — Core
        # would otherwise move every file key of the corpus, including post-plan and unproposed ones
        secret = "file-secret"
        record = {"id": "keys/platform/acme-file", "project": "acme", "role": "apps"}
        file_config = self._file_config({"keys": {secret: record}})
        core = FakeCore(self.stub, keys={"acme-file": {"project": "acme", "role": "apps",
                                                       "budget": {"policy": "acme/key-acme-file",
                                                                  "costObject": "acme"}}})
        entry = self._entry("acme-file", "file", "already-bound", {"project": "acme", "role": "apps"},
                            observed_binding={"policy": "acme/key-acme-file", "costObject": "acme"})
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path, file_config=file_config))
        self.assertEqual([], self.stub.requests_for("POST", "/v1/admin/config/file/migrate"))

    def test_a_pending_move_still_calls_migrate(self):
        secret = "file-secret"
        record = {"id": "keys/platform/acme-file", "project": "acme", "role": "apps"}
        file_config = self._file_config({"keys": {secret: record}})
        core = FakeCore(self.stub, roles={"apps": {"costLimit": {"day": 10, "month": 200}}},
                        keys={}, file_keys={secret: record})
        core.add_file_keys_route()
        entry = self._entry("acme-file", "file", "move", {"project": "acme", "role": "apps"},
                            target=self._target("acme-file", "acme"), name_occupied=False)
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path, file_config=file_config))
        self.assertEqual(1, len(self.stub.requests_for("POST", "/v1/admin/config/file/migrate")))

    def test_unproposed_file_entry_calls_no_migrate(self):
        # an unproposed entry is `skipped`, never `do`, so it does not open the gate. It is unbound
        # by construction, so the exit is 2 (enforce not proven safe) — the point here is the gate.
        secret = "file-secret"
        record = {"id": "keys/platform/acme-file", "project": "acme", "role": "apps"}
        file_config = self._file_config({"keys": {secret: record}})
        core = FakeCore(self.stub, keys={})
        core.file_keys = {secret: record}
        core.add_file_keys_route()
        entry = self._entry("acme-file", "file", "unproposed", {"project": "acme", "role": "apps"},
                            reason="the name is taken by a different key")
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(2, self._run(path, file_config=file_config))
        self.assertEqual([], self.stub.requests_for("POST", "/v1/admin/config/file/migrate"))


class BaseUrlMismatchTest(ApplyTestCase):
    """#9: a plan made against one deployment must not be applied to another."""

    def _plan_path(self, base_url):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"},
                            target=self._target("k", "P"))
        return self._plan_file(self._plan([entry], base_url=base_url))

    def test_base_url_mismatch_refuses_the_run_with_no_write(self):
        path = self._plan_path("https://staging.example")

        self.assertEqual(1, self._run(path))
        self.assertEqual([], self._write_calls())

    def test_base_url_match_runs(self):
        path = self._plan_path(self.stub.base_url)

        self.assertEqual(0, self._run(path))
        self.assertEqual(1, len(self.stub.requests_for("PUT", "/v1/keys/platform/k")))

    def test_override_flag_allows_a_deliberate_mismatch(self):
        path = self._plan_path("https://staging.example")

        self.assertEqual(0, self._run(path, allow_base_url_mismatch=True))
        self.assertEqual(1, len(self.stub.requests_for("PUT", "/v1/keys/platform/k")))

    def test_a_plan_without_a_base_url_is_not_refused(self):
        path = self._plan_path(None)

        self.assertEqual(0, self._run(path))
        self.assertEqual(1, len(self.stub.requests_for("PUT", "/v1/keys/platform/k")))


class NonFiniteAmountTest(ApplyTestCase):
    """#12: NaN and Infinity parse out of JSON but are not amounts."""

    def _plan_with_amount(self, value):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        target = self._target("k", "P")
        target["day"] = value
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=target)
        return self._plan_file(self._plan([entry]))

    def test_nan_refuses_the_plan(self):
        path = self._plan_with_amount(float("nan"))

        self.assertEqual(1, self._run(path))
        self.assertEqual([], self._write_calls())

    def test_infinity_refuses_the_plan(self):
        path = self._plan_with_amount(float("inf"))

        self.assertEqual(1, self._run(path))
        self.assertEqual([], self._write_calls())

    def test_the_literal_nan_token_in_the_file_refuses_the_plan(self):
        # json.load parses the bare NaN/Infinity literals by default, which is how they reach here
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        target = self._target("k", "P")
        target["month"] = 200
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=target)
        document = self._plan([entry])
        raw = json.dumps(document).replace('"month": 200', '"month": NaN')
        path = os.path.join(self._temp_dir.name, "nan-plan.json")
        with open(path, "w", encoding="utf-8") as stream:
            stream.write(raw)

        self.assertEqual(1, self._run(path))
        self.assertEqual([], self._write_calls())


class ExitCodeTest(ApplyTestCase):
    """#13 / D11: the exit-code contract — 0 clean, 1 failed, 2 enforce not proven safe."""

    def test_all_bound_and_clean_listing_exits_0(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path))

    def test_an_entry_failure_exits_1(self):
        core = FakeCore(self.stub, keys={"a": {"project": "P", "role": "r"},
                                         "b": {"project": "P", "role": "r"}})
        core.refuse_key_put["b"] = (422, "Policy 'P/key-b' pins a subject")
        entry_a = self._entry("a", "api", "bind", {"project": "P", "role": "r"}, target=self._target("a", "P"))
        entry_b = self._entry("b", "api", "bind", {"project": "P", "role": "r"}, target=self._target("b", "P"))
        path = self._plan_file(self._plan([entry_a, entry_b]))

        self.assertEqual(1, self._run(path))
        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual(1, report["exitStatus"])

    def test_unbound_keys_remaining_exits_2(self):
        # 'other' is a key the plan does not name: it stays unbound, so enforce would refuse a boot
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"},
                                         "other": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"}, target=self._target("k", "P"))
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(2, self._run(path))

        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual(2, report["exitStatus"])
        self.assertEqual(0, report["run"]["counts"].get("failed", 0))
        self.assertIn("keys/platform/other", {item["keyId"] for item in report["unboundKeys"]})

    def test_unproposed_entry_exits_2_not_0(self):
        # an unproposed key is unbound by construction: exit 2 flags it as enforce-unsafe
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "unproposed", {"project": "P", "role": "r"}, reason="no cost ceiling")
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(2, self._run(path))

    def test_unavailable_listing_exits_2(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r",
                                               "budget": {"policy": "P/key-k", "costObject": "P"}}})
        core.fail_listing = (500, "listing down")
        entry = self._entry("k", "api", "already-bound", {"project": "P", "role": "r"},
                            observed_binding={"policy": "P/key-k", "costObject": "P"})
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(2, self._run(path))

    def test_a_failure_wins_over_an_unbound_remainder(self):
        # 1 wins over 2: a failed entry is the louder signal and the operator fixes it either way
        core = FakeCore(self.stub, keys={"a": {"project": "P", "role": "r"},
                                         "b": {"project": "P", "role": "r"},
                                         "other": {"project": "P", "role": "r"}})
        core.refuse_key_put["b"] = (422, "Policy 'P/key-b' pins a subject")
        entry_a = self._entry("a", "api", "bind", {"project": "P", "role": "r"}, target=self._target("a", "P"))
        entry_b = self._entry("b", "api", "bind", {"project": "P", "role": "r"}, target=self._target("b", "P"))
        path = self._plan_file(self._plan([entry_a, entry_b]))

        self.assertEqual(1, self._run(path))

    def test_exit_2_is_printed_to_the_operator(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "unproposed", {"project": "P", "role": "r"}, reason="no ceiling")
        path = self._plan_file(self._plan([entry]))

        import contextlib
        import io
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            code = self._run(path)

        self.assertEqual(2, code)
        self.assertIn("exit 2", output.getvalue())


class DryRunLabelTest(ApplyTestCase):
    """#5: a dry-run's would-be writes are labelled `would-bind`, not `already-bound`."""

    def _bind_plan(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r"}})
        entry = self._entry("k", "api", "bind", {"project": "P", "role": "r"},
                            target=self._target("k", "P"))
        return core, self._plan_file(self._plan([entry]))

    def test_dry_run_row_is_would_bind(self):
        core, path = self._bind_plan()

        self.assertEqual(0, self._run(path, dry_run=True))

        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("would-bind", report["entries"][0]["outcome"])
        self.assertEqual("P/key-k", report["entries"][0]["policyPath"])
        self.assertEqual("P", report["entries"][0]["costObject"])

    def test_dry_run_counts_are_distinct_from_a_migrated_run(self):
        core, path = self._bind_plan()

        self._run(path, dry_run=True)
        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual({"would-bind": 1}, report["run"]["counts"])

    def test_a_real_run_is_bound_not_would_bind(self):
        core, path = self._bind_plan()

        self._run(path)
        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual({"bound": 1}, report["run"]["counts"])

    def test_dry_run_of_an_already_bound_entry_stays_already_bound(self):
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r",
                                               "budget": {"policy": "P/key-k", "costObject": "P"}}})
        entry = self._entry("k", "api", "already-bound", {"project": "P", "role": "r"},
                            observed_binding={"policy": "P/key-k", "costObject": "P"})
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(0, self._run(path, dry_run=True))
        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("already-bound", report["entries"][0]["outcome"])


class KeyWriteErrorReasonTest(ApplyTestCase):
    """#4: a read failure at write time is reported as itself, not as drift or a hand path."""

    def test_rebind_live_read_failure_keeps_the_verbatim_reason(self):
        # a hand-added rebind carries no observation, so apply reads the live record; a 503 there is
        # "the key service is unavailable", not "re-run plan" (which would send the operator the
        # wrong way after a transient failure)
        core = FakeCore(self.stub, keys={"k": {"project": "P", "role": "r",
                                               "budget": {"policy": "P/key-k", "costObject": "P"}}})
        core.refuse_key_get["k"] = (503, "the key service is unavailable")
        target = {"policyPath": "P/key-k-new", "costObject": "P", "day": 5, "month": 50,
                  "priority": 100, "copyCounters": False}
        entry = self._entry("k", "api", "already-bound", None, target=target,
                            observed_binding={"policy": "P/key-k", "costObject": "P"})
        path = self._plan_file(self._plan([entry]))

        self.assertEqual(1, self._run(path))

        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("failed", report["entries"][0]["outcome"])
        self.assertIn("unavailable", report["entries"][0]["reason"])
        self.assertNotIn("re-run plan", report["entries"][0]["reason"])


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

        # exit 2, not 0: the listing is the enforce signal, and an unavailable one is not a clean one
        # (review of #13, the exit-code contract)
        self.assertEqual(2, self._run(path))

        report = self._read_report(apply_module.report_path_for(path))
        self.assertEqual("unavailable", report["unboundKeysStatus"])
        self.assertEqual([], report["unboundKeys"])
        self.assertEqual(2, report["exitStatus"])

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
        # M6: a moved-and-bound file key is not listed though the file still declares it. The blob
        # key the endpoint "skips" (it is already there) is this file key — the record matches — so
        # the migrate row does not fail the entry (B1) and the bind lands.
        secret = "file-secret"
        record = {"id": "keys/platform/acme-file", "project": "acme", "role": "apps"}
        file_config = self._file_config({"keys": {secret: record}})
        core = FakeCore(self.stub, keys={"acme-file": {"project": "acme", "role": "apps"}})
        core.file_keys = {secret: record}
        core.add_file_keys_route()
        # the endpoint reports the key at the name as "already in blob": the blob key IS this key
        core.migrate_skip_secrets.add(secret)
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
