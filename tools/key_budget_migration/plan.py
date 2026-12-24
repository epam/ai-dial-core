"""``plan``: read the deployment, propose one budget policy per key, write the plan file.

Discovery (design D3): blob keys from the metadata listing and the key reads, file keys from the
operator-supplied config, roles from the role API with the file as fallback. The proposal (D4-D8)
mints one subject-less policy per key at ``<costObject>/key-<name>``, with the amounts taken from the
composite role ``costLimit`` (D6) and the cost object from the key's project (D7). The file-key name
resolution mirrors Core's hash formula (D14). No secret or token reaches the plan file (D13).
"""

import datetime
import hashlib
import json
import math
import os
import re
import sys

from tools.key_budget_migration import __version__, api

# ConfigPostProcessor.ENTITY_NAME_PATTERN: the shape of a path element (a cost object, a key or
# policy name). Mirrored so the plan refuses a project Core would refuse (D7).
ENTITY_NAME_PATTERN = re.compile(r"^[A-Za-z0-9._%:@\[\]()-]+$")

KEY_ID_PREFIX = "keys/platform/"
KEY_HASH_LENGTH = 12                      # ConfigFileMigrateController.KEY_HASH_LENGTH (D14)
POLICY_PRIORITY = 100                     # the fixed priority the plan records (D4)
# The fields a key read carries that a key write must not echo (D12, E1): the write-only secret
# ``key`` and ``id``, the binding ``budget`` (brought back as the target), and the read-only GET
# envelope. Core's key GET is ``ConfigResourceController.projectItem``: the stored ``Key`` plus
# ``name`` and ``status: "valid"``. ``Key`` has neither field, so echoing them in the bind PUT body
# gets ``400 Failed to parse Key at "name": unrecognized field``.
OBSERVED_RECORD_EXCLUDED_FIELDS = ("key", "id", "budget", "name", "status")
DEFAULT_USER_ROLE = "default"
WINDOWS = ("minute", "day", "week", "month")
# CostLimit's Long.MAX_VALUE sentinel: a window at it is no limit (D6).
UNLIMITED = 9223372036854775807
# The rule a zero day or month window is reported with (D6 review amendment): Core refuses a policy
# amount that is not greater than 0 (PolicyAssignmentValidator.validateAmounts, signum() <= 0), so a
# budget cannot state a hard block.
ZERO_WINDOW_REASON = ("the %s limit is zero: a budget cannot state a zero window — disable or remove "
                      "the key, or correct the roles' cost limit and re-run plan")

ENTRY_FIELDS = (
    "keyId", "source", "name", "status", "observedRecord", "observedBinding",
    "observedPolicy", "nameOccupied", "target", "reason", "warnings",
)


def is_valid_element(name):
    """True when ``name`` is one cost-object / path element: the pattern, without ``%`` (D7).

    ``fullmatch``, not ``match``: ``$`` also matches just before a trailing newline, so ``match``
    would accept ``"foo\\n"`` where Core's ``matcher.matches()`` does not — and the two uses of the
    pattern then diverge, the plan prefixing a hash name Core derives bare (D14).
    """
    return bool(name) and ENTITY_NAME_PATTERN.fullmatch(name) is not None and "%" not in name


def derive_hash_name(secret, project):
    """Core's blob name for an id-less file key: sha256(secret)[:12], prefixed by the project (D14).

    The endpoint (``ConfigFileMigrateController.collectKeys``) lowercases the project and prefixes it
    only when the project matches ``ENTITY_NAME_PATTERN``; otherwise the bare hash. This mirrors that
    formula so the plan shows the name the key will land under.
    """
    digest = hashlib.sha256(secret.encode("utf-8")).hexdigest()[:KEY_HASH_LENGTH]
    if project is not None and ENTITY_NAME_PATTERN.fullmatch(project) is not None:
        return project.lower() + "-" + digest
    return digest


def resolved_file_key_name(file_key, secret):
    """The blob name an endpoint move lands a file key under (D12, D14).

    A declared ``id`` keeps its path element; an id-less key gets the derived hash name. The name is
    the id's substring after the ``keys/platform/`` prefix, exactly as Core's endpoint computes it
    (``fileKey.getId().substring(Key.ID_PREFIX.length())``); a declared id without that prefix would
    make Core's ``substring`` over-strip, so the tool strips the same fixed length and leaves the
    mismatch to surface as a failed bind, never a silent wrong name.
    """
    declared_id = file_key.get("id")
    if declared_id:
        return declared_id[len(KEY_ID_PREFIX):]
    return derive_hash_name(secret, file_key.get("project"))


def merged_roles(record):
    """A key's roles: ``roles`` plus ``role``, the fold Core's ``getMergedRoles`` performs."""
    roles = list(record.get("roles") or [])
    if record.get("role"):
        roles.append(record["role"])
    return roles


def role_cost_limit(role):
    """A role's cost windows, or ``None`` when it sets no ``costLimit`` (an absent window is unlimited)."""
    if not role:
        return None
    cost_limit = role.get("costLimit")
    if cost_limit is None:
        return None
    return {window: cost_limit.get(window, UNLIMITED) for window in WINDOWS}


def composite_cost_limit(role_names, roles_by_name):
    """The composite cost limit of the roles, as the rate limiter computes it (D6).

    The largest amount per window across the roles, falling back to the ``default`` role when none of
    them sets one. A window at the unlimited sentinel is no limit.
    """
    unlimited = {window: UNLIMITED for window in WINDOWS}
    default = role_cost_limit(roles_by_name.get(DEFAULT_USER_ROLE)) or unlimited
    present = [role_cost_limit(roles_by_name.get(name)) for name in role_names]
    present = [limit for limit in present if limit is not None]
    if not role_names or not present:
        return default
    return {window: max(limit[window] for limit in present) for window in WINDOWS}


def _representable(amount):
    """The amount as a plan value, or ``None`` when the window is unlimited, zero or missing (D6).

    A policy amount must be greater than 0, so neither the unlimited sentinel nor a zero is a ceiling
    the tool can state; the window is dropped and, when both ``day`` and ``month`` drop, the key is
    `unproposed`.

    ``NaN``/``Infinity`` are unrepresentable too (M3): the file config is operator-supplied JSON and
    ``json.loads`` parses those bare literals, where ``nan <= 0`` and ``nan >= UNLIMITED`` are both
    false — the window would otherwise be carried into the plan and `json.dump` would write a bare
    ``NaN``, which `apply` then refuses as a whole-plan ``PlanError``. Treating it as
    unrepresentable keeps the failure on this one entry, and a NaN is a mistyped limit the operator
    must correct, not a ceiling the tool can state.
    """
    if not _is_finite_number(amount) or amount >= UNLIMITED or amount <= 0:
        return None
    return amount


def _is_finite_number(amount):
    """True when ``amount`` is a real, finite number the tool can state as a budget amount."""
    if isinstance(amount, bool) or not isinstance(amount, (int, float)):
        return False
    return math.isfinite(amount)


def policy_body(day, month, priority=POLICY_PRIORITY):
    """The policy the tool mints: subject-less, ``kind`` budget, ``quantity`` cost (D4, D5)."""
    cost = {}
    if day is not None:
        cost["day"] = day
    if month is not None:
        cost["month"] = month
    return {
        "priority": priority,
        "kind": "budget",
        "quantity": "cost",
        "object": "*",
        "per": ["subject"],
        "cost": cost,
    }


def policy_matches(stored, body):
    """True when the stored policy is exactly the policy we would write (idempotent retry, D4/D10)."""
    if not isinstance(stored, dict) or stored.get("subject"):
        return False
    for key, value in body.items():
        if stored.get(key) != value:
            return False
    return True


def observed_record(record):
    """The record minus the write-only secret and id, the binding, and the GET envelope (D12).

    The result is what the bind PUT body echoes and what ``apply`` compares live state against, so it
    drops everything a key write cannot take back — ``key``, ``id``, ``budget``, and the ``name`` /
    ``status`` envelope Core's key GET injects (E1).
    """
    return {field: value for field, value in record.items()
            if field not in OBSERVED_RECORD_EXCLUDED_FIELDS}


def load_file_config(path):
    """Read the deployment's ``aidial.config.json`` (D3). Raises ``ValueError`` on a bad file."""
    with open(path, "r", encoding="utf-8") as stream:
        try:
            document = json.load(stream)
        except ValueError as error:
            raise ValueError("file config %s is not valid JSON: %s" % (path, error))
    if not isinstance(document, dict):
        raise ValueError("file config %s must be a JSON object" % path)
    return document


def read_file_keys(file_config):
    """The ``keys`` map of the file config, as ``(secret, record)`` pairs (D3)."""
    keys = file_config.get("keys") or {}
    if not isinstance(keys, dict):
        raise ValueError("file config 'keys' must be an object")
    return list(keys.items())


def _discover_roles(client, role_names, file_config, roles_by_name):
    """Resolve each role: blob API, then the supplied file config, then the file view (D3).

    Returns the names that resolved nowhere. A role that resolves nowhere is not an error — the
    composite falls back to the ``default`` role, exactly as the rate limiter does (D6) — but the
    proposed amount may then differ from what the operator expects from the key's roles, so each such
    name is warned on the key that holds it.
    """
    file_roles = (file_config or {}).get("roles") or {}
    unresolved = []
    for name in role_names:
        role = client.get_role(name)
        if role is None and name in file_roles:
            role = file_roles[name]
        if role is None:
            role = client.get_file_role(name)
        if role is not None:
            roles_by_name[name] = role
        else:
            unresolved.append(name)
    return unresolved


def build_plan(client, base_url, file_config_path=None, generated_at=None):
    """Read Core and the file config, and return the plan document (D2, D12)."""
    file_config = load_file_config(file_config_path) if file_config_path else None

    api_records = {}
    for name in client.list_key_names():
        record = client.get_key(name)
        if record is not None:
            api_records[name] = record

    file_entries = []
    for secret, record in read_file_keys(file_config or {}):
        file_entries.append((secret, record))

    role_names = {DEFAULT_USER_ROLE}  # the fallback role of D6 is always read
    for record in api_records.values():
        role_names.update(merged_roles(record))
    for _secret, record in file_entries:
        role_names.update(merged_roles(record))

    roles_by_name = {}
    unresolved_roles = set(_discover_roles(client, sorted(role_names), file_config, roles_by_name))

    # A blob key a file entry stands for must not be listed twice: the file entry's name is the
    # resolved path element — the same key the blob listing returns — and the blob key is what that
    # file entry is, once moved (E3, D11/D12). Only a same-identity occupant is dropped; a blob key
    # at the name of a *different* identity is a genuine collision — the file entry is `unproposed`,
    # and the blob key stays listed, still bindable on its own.
    consumed_blob_names = set()
    for secret, record in file_entries:
        name = resolved_file_key_name(record, secret)
        occupant = api_records.get(name)
        if occupant is not None and _same_identity(occupant, record):
            consumed_blob_names.add(name)

    # copyCounters: the sole key of its project, API-managed or file-config (D8). The same-identity
    # pair of the de-dup above is one key, not two: a moved file key shows up both as the blob
    # occupant at its resolved name and as the file entry it stands for, so counting the occupant
    # besides the file entry would flip copyCounters off for the project's sole key and the bind
    # would drop this period's spend — the loss D8 rejects. Count the pair once by leaving the
    # consumed blob names out of the api-side count.
    project_counts = {}
    for name, record in api_records.items():
        if name in consumed_blob_names:
            continue
        project = record.get("project")
        project_counts[project] = project_counts.get(project, 0) + 1
    for _secret, record in file_entries:
        project = record.get("project")
        project_counts[project] = project_counts.get(project, 0) + 1

    entries = []
    for name in sorted(api_records):
        if name in consumed_blob_names:
            continue
        entries.append(_plan_api_key(
            client, name, api_records[name], roles_by_name, project_counts, unresolved_roles))
    seen_file_names = set()
    for secret, record in file_entries:
        entries.append(_plan_file_key(
            client, secret, record, api_records, roles_by_name, project_counts, seen_file_names,
            unresolved_roles))

    counts = {}
    for entry in entries:
        counts[entry["status"]] = counts.get(entry["status"], 0) + 1

    return {
        "version": __version__,
        "generatedAt": generated_at or datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "baseUrl": base_url,
        "fileConfig": file_config_path,
        "counts": counts,
        "entries": entries,
    }


def _proposal(client, name, record, roles_by_name, project_counts, unresolved_roles=frozenset()):
    """The target and unproposed reason for a key, from the composite limit and project (D4-D8).

    Returns ``(target, reason, warnings, stored)``: ``target`` is ``None`` when the key cannot be
    proposed for, and ``reason`` then says why; ``stored`` is the policy read at the proposed path
    (the create rule's observation, D4) — read once here and carried to the entry so the same path is
    not read a second time.
    """
    warnings = []
    project = record.get("project")
    cost_object = project
    if not is_valid_element(cost_object):
        return None, ("the project %r is not one cost-object name" % project), warnings, None

    # the policy path is ``<costObject>/key-<name>``, so the key's own name must be one path element
    # too: a name with a ``/`` or a ``%`` (or any other shape Core refuses) yields a policy path apply
    # would refuse with a whole-plan PlanError, so it fails this one entry instead (review of #13)
    if not is_valid_element(name):
        return None, ("the key name %r is not one path element, so no policy path can be derived"
                      % name), warnings, None

    role_names = merged_roles(record)
    composite = composite_cost_limit(role_names, roles_by_name)
    for role_name in sorted(set(role_names) & unresolved_roles):
        warnings.append("the role %r resolves nowhere (not in the role API, the file config or the "
                        "file view): its cost limit is not part of the composite below, which falls "
                        "back to the remaining roles or to 'default'" % role_name)
    # A zero window is a hard block the budget model cannot represent — Core refuses an amount that
    # is not greater than 0 — so the tool states no ceiling for that key rather than dropping the
    # block silently and handing the key more headroom than it has today (D6 review amendment).
    for window in ("day", "month"):
        if _is_finite_number(composite[window]) and composite[window] <= 0:
            return None, (ZERO_WINDOW_REASON % window), warnings, None
    # a non-finite limit (a mistyped NaN/Infinity in the file config) is not a ceiling either: it is
    # this entry failing, warned so the operator knows what to correct (M3)
    for window in ("day", "month"):
        if composite[window] is not None and not _is_finite_number(composite[window]):
            warnings.append("the %s limit is not a finite number and was not carried: correct the "
                            "roles' cost limit and re-run plan" % window)
    day = _representable(composite["day"])
    month = _representable(composite["month"])
    if day is None and month is None:
        return (None, ("the roles set no cost ceiling: no cost-limit role, or a zero or unlimited one"),
                warnings, None)
    for window in ("minute", "week"):
        if composite[window] < UNLIMITED:
            warnings.append("the %s limit was dropped: a budget has no %s window" % (window, window))

    policy_path = cost_object + "/key-" + name
    stored = client.get_policy(policy_path)
    if stored is not None and not policy_matches(stored, policy_body(day, month)):
        return None, ("the policy path %s is taken by another policy" % policy_path), warnings, stored

    copy_counters = project_counts.get(project, 0) == 1
    if not copy_counters:
        warnings.append("copyCounters is off: project %r holds more than one key" % project)

    target = {
        "policyPath": policy_path,
        "costObject": cost_object,
        "day": day,
        "month": month,
        "priority": POLICY_PRIORITY,
        "copyCounters": copy_counters,
    }
    return target, None, warnings, stored


def _plan_api_key(client, name, record, roles_by_name, project_counts, unresolved_roles=frozenset()):
    entry = _base_entry(name, "api", record)
    if record.get("budget"):
        entry["status"] = "already-bound"
        entry["observedBinding"] = record["budget"]
        return entry
    target, reason, warnings, stored = _proposal(
        client, name, record, roles_by_name, project_counts, unresolved_roles)
    entry["warnings"] = warnings
    if target is None:
        entry["status"] = "unproposed"
        entry["reason"] = reason
        return entry
    entry["status"] = "bind"
    entry["target"] = target
    entry["observedPolicy"] = stored
    return entry


def _plan_file_key(client, secret, record, api_records, roles_by_name, project_counts, seen_file_names,
                   unresolved_roles=frozenset()):
    name = resolved_file_key_name(record, secret)
    entry = _base_entry(name, "file", record)
    entry["source"] = "file"
    if record.get("budget"):
        entry["status"] = "already-bound"
        entry["observedBinding"] = record["budget"]
        entry["nameOccupied"] = name in api_records
        return entry

    occupant = api_records.get(name)
    entry["nameOccupied"] = occupant is not None
    if name in seen_file_names:
        entry["status"] = "unproposed"
        entry["reason"] = "the resolved name %s collides with another file key" % name
        return entry
    seen_file_names.add(name)

    target, reason, warnings, stored = _proposal(
        client, name, record, roles_by_name, project_counts, unresolved_roles)
    entry["warnings"] = warnings

    if occupant is not None:
        same = _same_identity(occupant, record)
        if not same:
            entry["status"] = "unproposed"
            entry["reason"] = "the name %s is taken by a different key" % name
            return entry
        if target is not None and _binding_matches(occupant.get("budget"), target):
            entry["status"] = "already-bound"
            entry["observedBinding"] = occupant.get("budget")
            return entry
        entry["warnings"] = warnings + [
            "the tool cannot see secrets: it assumes the key at %s is this file key, already moved" % name]
        if target is None:
            entry["status"] = "unproposed"
            entry["reason"] = reason
            return entry
        entry["status"] = "bind"
        entry["target"] = target
        entry["observedBinding"] = occupant.get("budget")
        entry["observedPolicy"] = stored
        return entry

    if target is None:
        entry["status"] = "unproposed"
        entry["reason"] = reason
        return entry
    entry["status"] = "move"
    entry["target"] = target
    entry["observedPolicy"] = stored
    return entry


def _base_entry(name, source, record):
    return {
        "keyId": KEY_ID_PREFIX + name,
        "source": source,
        "name": name,
        "status": None,
        "observedRecord": observed_record(record),
        "observedBinding": None,
        "observedPolicy": None,
        "nameOccupied": None,
        "target": None,
        "reason": None,
        "warnings": [],
    }


def _same_identity(occupant, file_record):
    """The occupant's project and roles equal the file key's (D12)."""
    return (occupant.get("project") == file_record.get("project")
            and set(merged_roles(occupant)) == set(merged_roles(file_record)))


def _binding_matches(binding, target):
    if not isinstance(binding, dict):
        return False
    return binding.get("policy") == target["policyPath"] and binding.get("costObject") == target["costObject"]


def write_plan(plan, path, force=False):
    """Write the plan document, refusing to overwrite an existing file unless ``force`` (F4).

    The plan is the reviewed artifact and hand edits to its target fields are the documented review
    workflow (D12), so a silent overwrite is the one way to lose that work; the writer refuses
    instead, and ``plan --force`` (or a caller passing ``force=True``) says the overwrite is
    intended. ``ValueError`` carries the reason, the same shape the other plan refusals take.
    """
    if os.path.exists(path) and not force:
        raise ValueError("%s already exists; pass --force to overwrite it (a reviewed plan's hand "
                         "edits are lost otherwise)" % path)
    with open(path, "w", encoding="utf-8") as stream:
        json.dump(plan, stream, indent=2, sort_keys=False)
        stream.write("\n")


def print_summary(plan):
    counts = plan["counts"]
    print("plan: %d entr%s" % (len(plan["entries"]), "y" if len(plan["entries"]) == 1 else "ies"))
    for status in ("bind", "move", "already-bound", "unproposed"):
        if counts.get(status):
            print("  %-14s %d" % (status, counts[status]))
    for entry in plan["entries"]:
        if entry["status"] == "unproposed":
            print("  unproposed %s: %s" % (entry["keyId"], entry["reason"]))
        for warning in entry.get("warnings") or []:
            print("  warning %s: %s" % (entry["keyId"], warning))


def run(client, args):
    """The ``plan`` command: build the plan, write it, print the summary (task 2.2).

    Every failure here is a message and exit 1, never a traceback: a missing or unreadable
    ``--file-config`` (``FileNotFoundError``/``PermissionError`` — both ``OSError``) and an
    unwritable ``--out`` are operator mistakes, not crashes, and the same is true of a refused
    overwrite (F4).
    """
    out = args.out or "key-migration-plan.json"
    try:
        if args.file_config:
            load_file_config(args.file_config)
        plan = build_plan(client, client.base_url, args.file_config)
        write_plan(plan, out, force=bool(getattr(args, "force", False)))
    except (ValueError, OSError) as error:
        print("error: %s" % error, file=sys.stderr)
        return 1
    except api.ApiError as error:
        print("error: %s" % error, file=sys.stderr)
        return 1
    except api.NetworkError as error:
        print("error: %s" % error, file=sys.stderr)
        return 1
    print_summary(plan)
    print("plan written to %s" % out)
    return 0
