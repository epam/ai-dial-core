"""``apply``: check each entry against live state, write the plan, report what happened (D2, D10, D15).

Per run (D10): every entry's policy ``PUT`` first (a key write checks the binding against the stored
policy), then the one migrate call when a planned file move is pending (D9), then each entry's key
``PUT`` — the observed record plus the target budget, never a secret. A failed entry never stops the
run; the run ends by listing the unbound keys (D11) and writing the run report (D15).

The exit status is the operator contract (D11 review amendment): ``0`` everything bound and the
closing listing clean; ``1`` an entry or the run failed; ``2`` no entry failed but enforce is not
proven safe (unbound keys remain, or the listing could not be read).
"""

import datetime
import hashlib
import json
import math
import os
import re
import urllib.parse

from tools.key_budget_migration import __version__, api, plan as plan_module

PLAN_ENTRY_FIELDS = set(plan_module.ENTRY_FIELDS)
TARGET_FIELDS = {"policyPath", "costObject", "day", "month", "priority", "copyCounters"}
VALID_STATUSES = {"bind", "move", "already-bound", "unproposed"}
VALID_SOURCES = {"api", "file"}
_TARGET_INT_FIELDS = ("priority",)
_TARGET_NUMBER_FIELDS = ("day", "month")
RERUN_REASON = "the live state no longer matches the plan: re-run plan"
# A file entry whose migrate call reported nothing for it: the row correlates by name (D14), so with
# no row the tool cannot tell a move that landed from one that never ran (D9).
MIGRATE_UNREPORTED_REASON = ("the migrate call did not report this file key: no row for the resolved "
                             "name %s; check the file config and re-run (see the runbook)")
# The key-write identity rule: existence is not identity (D2 review amendment).
IDENTITY_MISMATCH_REASON = ("a different key already occupies %s: the live record does not match the "
                            "plan's observation, so the file key was not moved there — re-run plan "
                            "and check for a name collision (see the runbook)")
# What the run report's exitStatus may say. Exit 0 is the only value that means the deployment is
# safe to switch to enforce; exit 2 says no entry failed but the closing listing left unbound keys
# (or could not be read), so enforce is not proven safe (D11 review amendment).
EXIT_OK = 0
EXIT_FAILURE = 1
EXIT_ENFORCE_UNSAFE = 2


def _unbound_unavailable(reason):
    """The closing report's shape when the listing itself could not be taken (D11, D15).

    It is not the same as "no unbound keys": the runbook makes that set the mode-switch signal, so an
    unavailable listing must never read as empty.
    """
    return {"status": "unavailable", "reason": reason, "keys": []}


class PlanError(ValueError):
    """The plan file is malformed; the whole run is refused (D12)."""


def report_path_for(plan_path):
    """The default report path: the plan's name with ``-report`` before the extension (D15)."""
    root, extension = os.path.splitext(plan_path)
    if not extension:
        return root + "-report"
    return root + "-report" + extension


def load_plan(path):
    """Read and validate the plan file; raises :class:`PlanError` when malformed (D12)."""
    try:
        with open(path, "r", encoding="utf-8") as stream:
            document = json.load(stream)
    except OSError as error:
        raise PlanError("cannot read the plan file %s: %s" % (path, error))
    except ValueError as error:
        raise PlanError("the plan file %s is not valid JSON: %s" % (path, error))
    _validate_plan(document)
    return document


def _validate_plan(document):
    if not isinstance(document, dict):
        raise PlanError("the plan must be a JSON object")
    entries = document.get("entries")
    if not isinstance(entries, list):
        raise PlanError("the plan must have an 'entries' list")
    for entry in entries:
        _validate_entry(entry)


def _validate_entry(entry):
    if not isinstance(entry, dict):
        raise PlanError("every plan entry must be an object")
    unknown = set(entry) - PLAN_ENTRY_FIELDS
    if unknown:
        raise PlanError("entry %r has unknown fields: %s" % (entry.get("keyId"), sorted(unknown)))
    for field in ("keyId", "source", "name", "status"):
        if not entry.get(field):
            raise PlanError("entry %r is missing %s" % (entry.get("keyId"), field))
    if entry["source"] not in VALID_SOURCES:
        raise PlanError("entry %r has an unknown source %r" % (entry["keyId"], entry["source"]))
    if entry["status"] not in VALID_STATUSES:
        raise PlanError("entry %r has an unknown status %r" % (entry["keyId"], entry["status"]))
    key_id = entry["keyId"]
    expected_id = plan_module.KEY_ID_PREFIX + entry["name"]
    if key_id != expected_id:
        raise PlanError("entry %r: keyId must be %s" % (key_id, expected_id))
    target = entry.get("target")
    if entry["status"] in ("bind", "move"):
        if not isinstance(target, dict):
            raise PlanError("entry %r: a %s entry needs a target" % (key_id, entry["status"]))
        _validate_target(key_id, target)
    if entry["status"] == "already-bound" and target is not None:
        # the documented rebind: a hand-edited target for a key already bound (D12)
        if not isinstance(target, dict):
            raise PlanError("entry %r: an already-bound target must be an object" % key_id)
        _validate_target(key_id, target)


def _validate_target(key_id, target):
    unknown = set(target) - TARGET_FIELDS
    if unknown:
        raise PlanError("entry %r: target has unknown fields: %s" % (key_id, sorted(unknown)))
    policy_path = target.get("policyPath")
    cost_object = target.get("costObject")
    if not isinstance(policy_path, str) or not policy_path:
        raise PlanError("entry %r: target.policyPath is required" % key_id)
    if not isinstance(cost_object, str) or not cost_object:
        raise PlanError("entry %r: target.costObject is required" % key_id)
    _validate_policy_path(key_id, policy_path)
    if "priority" not in target or not _is_int(target["priority"]):
        raise PlanError("entry %r: target.priority must be an integer" % key_id)
    for field in _TARGET_NUMBER_FIELDS:
        if field in target and target[field] is not None and not _is_number(target[field]):
            # NaN and Infinity parse out of JSON but are not amounts: lenient json.loads accepts the
            # bare literals and NaN <= 0 is False, so without the finiteness check they would pass
            # validation and reach Core as an invalid body every entry then fails with a 400.
            raise PlanError("entry %r: target.%s must be a finite number" % (key_id, field))
    day = target.get("day")
    month = target.get("month")
    if day is None and month is None:
        raise PlanError("entry %r: target must set target.day or target.month" % key_id)
    for field, value in (("day", day), ("month", month)):
        if value is not None and value <= 0:
            raise PlanError("entry %r: target.%s must be greater than 0" % (key_id, field))
    if not isinstance(target.get("copyCounters"), bool):
        raise PlanError("entry %r: target.copyCounters must be a boolean" % key_id)


def _validate_policy_path(key_id, policy_path):
    if policy_path.startswith("/") or plan_module.KEY_ID_PREFIX in policy_path:
        raise PlanError("entry %r: target.policyPath %r is not a policy path" % (key_id, policy_path))
    if not re.match(r"^[^/]+(/[^/]+)?$", policy_path):
        raise PlanError("entry %r: target.policyPath %r must be at most one folder level"
                        % (key_id, policy_path))
    for element in policy_path.split("/"):
        if not plan_module.is_valid_element(element):
            raise PlanError("entry %r: target.policyPath %r has an invalid element %r"
                            % (key_id, policy_path, element))


def _is_int(value):
    return isinstance(value, int) and not isinstance(value, bool)


def _is_number(value):
    return _is_int(value) or (isinstance(value, float) and math.isfinite(value))


# -- the run -----------------------------------------------------------------

def run(client, args):
    """The ``apply`` command: preconditions, writes, then the report (task 3.2)."""
    plan_path = args.out or "key-migration-plan.json"
    try:
        document = load_plan(plan_path)
    except PlanError as error:
        print("error: %s" % error)
        return EXIT_FAILURE

    with open(plan_path, "rb") as stream:
        plan_digest = hashlib.sha256(stream.read()).hexdigest()

    entries = document["entries"]
    file_config = None
    if args.file_config:
        # loaded whenever given: the closing unbound report enumerates the file side from it, so a
        # key added to the file after the plan is reported even when the plan holds no file entries
        try:
            file_config = plan_module.load_file_config(args.file_config)
        except (ValueError, OSError) as error:
            print("error: %s" % error)
            return EXIT_FAILURE
    if any(entry["source"] == "file" for entry in entries) and file_config is None:
        print("error: the plan holds file keys; --file-config is required")
        return EXIT_FAILURE

    # A plan made against one deployment must not be applied to another: the key records can match
    # while the base URL does not, so the whole run is refused before any write unless the operator
    # says the mismatch is deliberate.
    planned_base_url = document.get("baseUrl")
    if (planned_base_url and planned_base_url != client.base_url
            and not getattr(args, "allow_base_url_mismatch", False)):
        print("error: the plan was built against %s but this run targets %s; re-run plan, or pass "
              "--allow-base-url-mismatch when the difference is deliberate"
              % (planned_base_url, client.base_url))
        return EXIT_FAILURE

    try:
        # a file config whose 'keys' is not an object is refused the same way as an unreadable file
        file_keys_by_secret = dict(plan_module.read_file_keys(file_config or {}))
    except ValueError as error:
        print("error: %s" % error)
        return EXIT_FAILURE
    dry_run = bool(getattr(args, "dry_run", False))
    started_at = datetime.datetime.now(datetime.timezone.utc).isoformat()

    # Layer 1: precondition checks. Every entry is classified before any write, and a drifted entry
    # fails only itself (D2, D10): the entries that pass their own checks are still written even when
    # another entry drifts — the failure isolation D10 asks for, and what makes the closing report an
    # accurate list of what remains.
    checked = [(entry, _evaluate(client, entry, file_keys_by_secret)) for entry in entries]

    outcomes = {}
    for entry, (action, reason) in checked:
        if action == "fail":
            outcomes[id(entry)] = ("failed", reason)
        elif action == "done":
            outcomes[id(entry)] = ("already-bound", None)
        elif action == "skip":
            outcomes[id(entry)] = ("skipped", reason)

    if not dry_run:
        _write_policies(client, checked, outcomes)
        # Only when a planned move is still pending: the migrate endpoint moves every file key
        # server-side, so firing it on a finished plan would move keys the plan never described —
        # those added after the plan and those it marked unproposed — and break D10's no-op re-run.
        if any(action == "do" and entry["status"] == "move" for entry, (action, _reason) in checked):
            _migrate(client, checked, outcomes)
        _write_keys(client, checked, outcomes)

    unbound = _list_unbound(client, entries, outcomes, file_config, dry_run)
    report_entries = [_report_row(entry, outcomes.get(id(entry), _default_outcome(entry, dry_run)))
                      for entry in entries]
    _print_summary(report_entries, unbound)

    exit_status = _exit_status(report_entries, unbound)
    report = _build_report(document, plan_path, plan_digest, client.base_url, dry_run,
                           started_at, report_entries, unbound, exit_status)
    report_out = getattr(args, "report_out", None) or report_path_for(plan_path)
    try:
        with open(report_out, "w", encoding="utf-8") as stream:
            json.dump(report, stream, indent=2)
            stream.write("\n")
    except OSError as error:
        print("error: could not write the run report to %s: %s" % (report_out, error))
        return EXIT_FAILURE
    if exit_status == EXIT_ENFORCE_UNSAFE:
        _print_enforce_unsafe(unbound)
    return exit_status


def _exit_status(report_entries, unbound):
    """The run's exit status: the operator contract (D11 review amendment).

    ``0`` — every entry ended bound or already-bound and the closing unbound listing is clean: the
    only value that means the deployment is safe to switch to ``enforce``. ``1`` — some entry failed
    or the run itself failed. ``2`` — no entry failed, but enforce is *not proven safe*: unbound keys
    remain from any population (an unproposed entry, a failed-or-skipped entry, a key added after the
    plan, or a listing that could not be read). ``1`` wins over ``2``.
    """
    if any(row["outcome"] == "failed" for row in report_entries):
        return EXIT_FAILURE
    if unbound.get("status") != "ok" or unbound.get("keys"):
        return EXIT_ENFORCE_UNSAFE
    return EXIT_OK


def _print_enforce_unsafe(unbound):
    if unbound.get("status") != "ok":
        print("exit 2: the unbound-key listing is unavailable, so a clean deployment is not proven; "
              "resolve the listing failure and re-apply before switching to enforce")
    else:
        print("exit 2: %d key(s) remain unbound, so the deployment would refuse to start in "
              "enforce; resolve them and re-apply before switching to enforce" % len(unbound["keys"]))


def _evaluate(client, entry, file_keys_by_secret):
    """Classify an entry as ``do`` (write it), ``done`` (already at target), ``skip`` or ``fail``.

    Returns ``(action, reason)``. ``done``/``already-bound`` and ``skip``/``unproposed`` need no
    write, so a re-run on a migrated deployment writes nothing (D10). A drift — the binding, project,
    roles, the observed record or the observed policy changed, or the policy path was taken — is a
    ``fail`` with the "re-run plan" reason (D2). For a ``do`` entry ``apply`` (re-)writes the plan.
    An ``already-bound`` entry carrying a hand-edited target is the documented rebind (D12) and takes
    the same drift + write path as a bind.
    """
    status = entry["status"]
    if status == "unproposed":
        return "skip", entry.get("reason")
    observed_record = entry.get("observedRecord") or {}
    target = entry.get("target")

    try:
        candidates = _candidate_records(client, entry, file_keys_by_secret)
    except (api.ApiError, api.NetworkError) as error:
        return "fail", _error_reason(error)

    if status == "already-bound" and target is None:
        # the plan saw a binding; the key is done while it still holds one
        if any(candidate.get("budget") for candidate in candidates):
            return "done", None
        return "fail", RERUN_REASON

    # A blob occupant already bound is either the plan's own outcome in place — its binding is the
    # plan's target, so the entry is done (D10) — or drift. Drift only when the live binding differs
    # from the plan's observation (D2): a file key's occupant bound to another policy is recorded as
    # ``observedBinding`` by ``plan`` (status ``bind``), so it is not drift and falls through to the
    # write below, which re-points it at the target. An API ``bind`` has no observed binding, so a
    # live binding there really is drift (H2).
    blob = candidates[0] if candidates else None
    if blob is not None and blob.get("budget"):
        if _binding_at_target(blob, target):
            return "done", None
        if entry["status"] in ("bind", "move") and blob.get("budget") != entry.get("observedBinding"):
            return "fail", RERUN_REASON

    # a bind/move entry (or a rebind): the live state must still match the plan's observation.
    if entry.get("observedRecord"):
        matched = next((c for c in candidates if _observed_matches(c, observed_record)), None)
        if matched is None:
            return "fail", RERUN_REASON
        if matched.get("budget") != entry.get("observedBinding"):
            return "fail", RERUN_REASON
    # else: a rebind the plan carried no key observation for (a hand-added target) — nothing to
    # drift against; the write below echoes the live record it reads.

    try:
        stored_policy = client.get_policy(target["policyPath"])
    except (api.ApiError, api.NetworkError) as error:
        return "fail", _error_reason(error)
    if not _policy_equals(stored_policy, entry.get("observedPolicy")):
        return "fail", RERUN_REASON
    return "do", None


def _error_reason(error):
    """The verbatim reason a call failed with: Core's body, or the network error's own text."""
    if isinstance(error, api.ApiError) and error.body:
        return error.body
    return str(error)


def _candidate_records(client, entry, file_keys_by_secret):
    """The records the entry's live state may be found in, most authoritative first.

    For an API key, the single key read. For a file key, the blob key at the resolved name first —
    it is the key itself once the move has landed, and carries the binding — then the file record.
    """
    records = []
    if entry["source"] == "api":
        blob = client.get_key(entry["name"])
        if blob is not None:
            records.append(blob)
        return records
    blob = client.get_key(entry["name"])
    if blob is not None:
        records.append(blob)
    secret = _match_file_secret(file_keys_by_secret, entry)
    if secret is not None:
        records.append(file_keys_by_secret[secret])
    return records


def _observed_matches(live, observed_record):
    # both sides through the same strip, so a plan recorded before the envelope fix still matches
    return _observed(live) == plan_module.observed_record(observed_record)


def _binding_at_target(live, target):
    binding = live.get("budget")
    if not isinstance(binding, dict):
        return False
    return binding.get("policy") == target["policyPath"] and binding.get("costObject") == target["costObject"]


def _observed(record):
    return plan_module.observed_record(record)


def _policy_equals(live, observed):
    if live is None and observed is None:
        return True
    if live is None or observed is None:
        return False
    return _canonical(live) == _canonical(observed)


def _canonical(value):
    return json.dumps(value, sort_keys=True)


def _match_file_secret(file_keys_by_secret, entry):
    for secret, record in file_keys_by_secret.items():
        if plan_module.resolved_file_key_name(record, secret) == entry["name"]:
            return secret
    return None


def _writes(entry):
    """True when a ``do`` entry lands a money-plane write: a bind/move, or a rebind (D12)."""
    return entry["status"] in ("bind", "move") or (entry["status"] == "already-bound"
                                                   and entry.get("target") is not None)


def _write_policies(client, checked, outcomes):
    for entry, (action, _reason) in checked:
        if action != "do" or not _writes(entry):
            continue
        target = entry["target"]
        body = plan_module.policy_body(target["day"], target["month"], target["priority"])
        try:
            client.put_policy(target["policyPath"], body)
            outcomes[id(entry)] = ("policy-written", None)
        except api.ApiError as error:
            outcomes[id(entry)] = ("failed", error.body)
        except api.NetworkError as error:
            outcomes[id(entry)] = ("failed", str(error))


def _migrate(client, checked, outcomes):
    """The one migrate call over the plan's file entries (D9).

    A Core refusal or a network failure is not a crash: the entries that were about to move or bind
    are marked failed with the verbatim message — each one, since the whole file corpus is moved in
    this single call — and the run continues to the closing listing and the report (D10, D15).

    The per-row results are consumed, not discarded. A ``do`` file entry whose row is ``failed`` (Core
    refused it — a derived-name collision) or carries a status the tool does not know is failed here,
    with Core's reason verbatim, and one the endpoint reported no row for at all is failed as
    unreported: the run never binds at a name the migrate call did not account for (D9, B1). Core's
    ``skipped`` row ("already in blob") is *not* a failure here — it means a blob key with this
    secret already exists, which is the moved-but-unbound re-run the tool exists to repair; whether
    that occupant is *this* file key is settled by the identity check at the write (B1).
    """
    try:
        results = client.migrate_keys()
    except api.ApiError as error:
        _fail_file_entries(checked, outcomes, error.body)
        return
    except api.NetworkError as error:
        _fail_file_entries(checked, outcomes, str(error))
        return
    _apply_migrate_results(checked, outcomes, results)


def _apply_migrate_results(checked, outcomes, results):
    """Consume the per-row results for the plan's pending ``move`` entries (D9, B1).

    A row Core ``failed``, a row carrying any other unknown status, and a ``move`` entry with no row
    at all each fail that entry. A row Core ``skipped`` — for keys, Core's own idempotency check
    saying the secret already lives in *some* blob key, possibly under an unrelated name
    (``ConfigFileMigrateController.collectKeys``) — is **not** itself a failure: whether the key at
    the resolved name is the plan-observed one is exactly what the write-time identity check settles,
    and failing here would reject the moved-but-unbound re-run the tool exists to repair. Scoped to
    ``do`` ``file`` ``move`` entries: an entry already ``bound``/``already-bound`` is a finished entry
    on a legitimate re-run, and the endpoint moving a key it already moved is not that entry's
    failure.

    Rows correlate by the resolved name in the row's ``resourceUrl`` — the only correlate a row
    carries (D14) — which Core percent-encodes, so ``_row_name`` decodes it first.
    """
    rows = {_row_name(result): result for result in results or []}
    for entry, (action, _reason) in checked:
        if action != "do" or entry["source"] != "file" or entry["status"] != "move":
            continue
        row = rows.get(entry["name"])
        if row is None:
            outcomes[id(entry)] = ("failed", MIGRATE_UNREPORTED_REASON % entry["name"])
            continue
        status = row.get("status")
        if status in ("migrated", "skipped"):
            outcomes[id(entry)] = ("migrate-ok", None)
            continue
        reason = row.get("reason") or "the migrate call did not move this file key"
        outcomes[id(entry)] = ("failed", "%s (migrate reported %r for %s)"
                               % (reason, status, entry["name"]))


def _row_name(result):
    """The resolved key name a migrate result row names, or ``None`` when it carries no useable one.

    Core builds the row's ``resourceUrl`` from the canonical id through ``UrlUtil.encodePath`` — a
    percent-encoding per path segment (``UrlUtilTest``: ``[Playback]`` → ``%5BPlayback%5D``) — so the
    name is decoded before it is compared against the plan's resolved names, which are stored raw.
    Without the decode any key whose name Core encodes (``[``, ``]``, a space, non-ASCII: all legal
    per ``ENTITY_NAME_PATTERN``) would look unreported and be failed on a migrate that succeeded (F1).
    ``unquote`` is the exact inverse for these segment-level escapes; a literal ``%`` cannot appear in
    a valid element (both ``is_valid_element`` and Core's own check forbid it), so no ambiguity is
    introduced.
    """
    resource_url = result.get("resourceUrl") if isinstance(result, dict) else None
    if not isinstance(resource_url, str):
        return None
    prefix = plan_module.KEY_ID_PREFIX
    segment = resource_url[len(prefix):] if resource_url.startswith(prefix) else resource_url
    return urllib.parse.unquote(segment)


def _fail_file_entries(checked, outcomes, reason):
    for entry, (action, _reason) in checked:
        if action == "do" and entry["source"] == "file":
            outcomes[id(entry)] = ("failed", reason)


def _write_keys(client, checked, outcomes):
    for entry, (action, _reason) in checked:
        if action != "do" or not _writes(entry):
            continue
        if outcomes.get(id(entry), (None, None))[0] == "failed":
            continue
        # Existence is not identity (D2 review amendment). For a file ``move`` the key the migrate
        # call lands must be at this name; a key of any other identity there is an unrelated key a
        # bind would overwrite wholesale — its project, roles and budget replaced by the file key's.
        # An unresolvable name is a possibly-different key too: never write from a perhaps.
        if entry["status"] == "move":
            live, error = _read_key_at_name(client, entry["name"])
            if error is not None:
                outcomes[id(entry)] = ("failed", _error_reason(error))
                continue
            if live is None:
                outcomes[id(entry)] = ("failed", _hand_path_reason(entry))
                continue
            expected = entry.get("observedRecord")
            if expected is not None and not _observed_matches(live, expected):
                outcomes[id(entry)] = ("failed", IDENTITY_MISMATCH_REASON % entry["name"])
                continue
        body, error = _key_write_body(client, entry)
        if error is not None:
            outcomes[id(entry)] = ("failed", _error_reason(error))
            continue
        if body is None:
            outcomes[id(entry)] = ("failed", RERUN_REASON)
            continue
        target = entry["target"]
        body["budget"] = {"policy": target["policyPath"], "costObject": target["costObject"]}
        try:
            client.put_key(entry["name"], body, copy_counters=bool(target["copyCounters"]))
            outcomes[id(entry)] = ("bound", None)
        except api.ApiError as error:
            outcomes[id(entry)] = ("failed", error.body)
        except api.NetworkError as error:
            outcomes[id(entry)] = ("failed", str(error))


def _key_write_body(client, entry):
    """The key body, or ``(None, error)`` when it cannot be built.

    The update arm preserves only omitted *encrypted* fields, so the whole readable record must be
    echoed (D9, D12). ``observed_record`` strips the read-only fields a key write cannot take back —
    the ``name``/``status`` GET envelope included (E1) — so a plan that carries them still writes a
    clean body. For a rebind the plan carries no observation, so the live record is read; a read that
    fails is the entry's reason — a 503 or a timeout is not drift, and sending the operator to
    "re-run plan" for it sends them the wrong way (review of #4).
    """
    if entry.get("observedRecord"):
        return plan_module.observed_record(entry["observedRecord"]), None
    try:
        live = client.get_key(entry["name"])
    except (api.ApiError, api.NetworkError) as error:
        return None, error
    if live is None:
        return None, None
    return _observed(live), None


def _read_key_at_name(client, name):
    """The key at ``name`` and ``None`` for no error, or ``(None, error)`` when the read failed."""
    try:
        return client.get_key(name), None
    except (api.ApiError, api.NetworkError) as error:
        return None, error


def _hand_path_reason(entry):
    return ("no key at %s after the migrate call: the secret may already live under another blob "
            "name; bind the key that holds the secret by hand (see the runbook)" % entry["name"])


def _default_outcome(entry, dry_run=False):
    """The projected outcome of an entry the run wrote nothing for.

    On a ``--dry-run`` a ``do`` entry's write never happens, so its outcome is the projection
    ``would-bind`` — not ``already-bound``, which would make a dry-run of an unmigrated deployment
    read exactly like a migrated one and would show a write Core will refuse (the 409 on an
    id-bearing file key) as clean (review of #5). An ``unproposed`` entry is ``skipped``.
    """
    if entry["status"] == "unproposed":
        return ("skipped", entry.get("reason"))
    if dry_run and _writes(entry):
        return ("would-bind", None)
    # an already-bound entry with a target was written on a passing run, so a write that never
    # happened reports the plan's outcome; so does a bind/move already at its target.
    return ("already-bound", None)


def _list_unbound(client, entries, outcomes, file_config, dry_run=False):
    """The keys the boot guard would refuse enforce for, each with the source of its entry (D11, D15).

    Mirrors ``KeyValidator.findUnboundKeys``: a blob key is unbound when its read's ``budget`` field
    is absent; a file key the file still declares is reported only when no moved-and-bound entry
    stands for it (the API's key stands for it once it moved). The blob side is enumerated live — a
    key added to the deployment after the plan is seen — and the file side from the supplied file
    config, so a key added to the file after the plan is seen too (D11). When the listing itself
    cannot be taken, that is reported as unavailable, never as an empty (clean) set (D11, D15).

    ``bound_names`` — the entries the run projects as ``bound``/``already-bound``/``would-bind`` — is
    what the file side already skips on, since a moved-and-bound entry's API key stands for its file
    key. On a ``dry_run`` no write lands, so the blob side honours the same projection: a listed key
    the run would bind (labelled ``would-bind``) stays out of the listing, so the closing report
    agrees with the summary instead of naming a key the summary calls ``would-bind``. A real run
    needs no such skip — the writes landed, so those keys are bound and their live read no longer
    reports them.
    """
    try:
        names = client.list_key_names()
    except (api.ApiError, api.NetworkError) as error:
        return _unbound_unavailable(_error_reason(error))
    source_by_name = {entry["name"]: entry["source"] for entry in entries}
    bound_names = {entry["name"] for entry in entries
                   if outcomes.get(id(entry), _default_outcome(entry, dry_run))[0]
                   in ("bound", "already-bound", "would-bind")}
    items = {}
    for name in names:
        if dry_run and name in bound_names:
            continue  # the run projects this key bound; no write landed to make the live read say so
        try:
            record = client.get_key(name)
        except (api.ApiError, api.NetworkError) as error:
            return _unbound_unavailable("could not read key %s: %s" % (name, _error_reason(error)))
        if record is not None and not record.get("budget"):
            items["keys/platform/" + name] = source_by_name.get(name, "api")
    try:
        file_side = _file_side_entries(entries, file_config)
    except ValueError as error:
        return _unbound_unavailable("the file config could not be read: %s" % error)
    for _secret, name in file_side:
        if name in bound_names:
            continue  # the API's key stands for this file key once it moved and bound
        items.setdefault("keys/platform/" + name, "file")
    return {"status": "ok", "keys": [{"keyId": key_id, "source": items[key_id]}
                                     for key_id in sorted(items)]}


def _file_side_entries(entries, file_config):
    """The file-side keys of the closing report, as ``(secret, name)`` pairs (D11).

    The plan's own file entries carry the resolved name; any key the file declares beyond the plan is
    enumerated from the file config, so a key added after ``plan`` is seen (D11). The secret is the
    plan entry's file key where the file still declares it, else ``None``.
    """
    file_keys = dict(plan_module.read_file_keys(file_config or {}))
    result = []
    seen_names = set()
    for entry in entries:
        if entry["source"] == "file":
            result.append((_match_file_secret(file_keys, entry), entry["name"]))
            seen_names.add(entry["name"])
    for secret, record in file_keys.items():
        name = plan_module.resolved_file_key_name(record, secret)
        if name not in seen_names:
            result.append((secret, name))
    return result


def _report_row(entry, outcome):
    outcome_name, reason = outcome
    row = {"keyId": entry["keyId"], "source": entry["source"], "name": entry["name"],
           "outcome": outcome_name}
    if outcome_name in ("bound", "would-bind"):
        # a dry-run's projection carries the same target fields a real bind row does, so the
        # projected run is reviewable in the report as the write it would make (review of #5)
        target = entry["target"]
        row["policyPath"] = target["policyPath"]
        row["costObject"] = target["costObject"]
        row["copyCounters"] = target["copyCounters"]
    elif outcome_name == "skipped":
        row["reason"] = entry.get("reason") or reason or ""
    elif outcome_name == "failed":
        row["reason"] = reason or ""
    return row


def _print_summary(rows, unbound):
    counts = {}
    for row in rows:
        counts[row["outcome"]] = counts.get(row["outcome"], 0) + 1
    print("apply: %d entr%s" % (len(rows), "y" if len(rows) == 1 else "ies"))
    for outcome in ("bound", "would-bind", "already-bound", "skipped", "failed"):
        if counts.get(outcome):
            print("  %-14s %d" % (outcome, counts[outcome]))
    for row in rows:
        if row["outcome"] == "failed":
            print("  failed %s: %s" % (row["keyId"], row["reason"]))
    if unbound.get("status") == "unavailable":
        print("unbound keys: listing unavailable (%s)" % unbound.get("reason"))
        return
    keys = unbound.get("keys", [])
    print("unbound keys (%d):" % len(keys))
    for item in keys:
        print("  %s (%s)" % (item["keyId"], item["source"]))


def _build_report(document, plan_path, plan_digest, base_url, dry_run, started_at,
                  entries, unbound, exit_status):
    counts = {}
    for row in entries:
        counts[row["outcome"]] = counts.get(row["outcome"], 0) + 1
    run_context = {
        "startedAt": started_at,
        "toolVersion": __version__,
        "baseUrl": base_url,
        "planPath": plan_path,
        "planSha256": plan_digest,
        "dryRun": dry_run,
        "counts": counts,
    }
    return {
        "run": run_context,
        "entries": entries,
        "unboundKeys": unbound.get("keys", []),
        "unboundKeysStatus": unbound.get("status", "ok"),
        "exitStatus": exit_status,
    }
