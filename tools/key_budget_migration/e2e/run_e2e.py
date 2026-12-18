"""End-to-end acceptance gate for the key-migration tool against a local Core (change group 6).

The stub suites prove the tool does what we believe Core wants; only a real Core proves the boot
guard passes and migrated keys keep authenticating. This harness drives a local, compose-run DIAL
Core stack that carries #2369 through the whole ``plan``/``apply`` cycle and asserts the accepted
outcome.

Nothing about the environment is committed: the stack's location, its Core base URL and the admin
credential are run-time inputs, taken from arguments and the environment exactly as the tool takes
its credential (design D13). The harness reads the stack's ``docker compose config --format json``
(which resolves interpolation and merge), never writes into the stack's directory, and runs the whole
e2e stack under its own compose project so a stack the developer already runs is untouched.

Usage (all inputs are examples the developer supplies at run time):

    python tools/key_budget_migration/e2e/run_e2e.py \\
        --compose-dir /path/to/stack \\
        --dynamic-config /path/to/stack/aidial.config.json \\
        --probe-deployment gpt-4 \\
        --compose-command "docker compose"

Exit status is 0 when the gate is green. The harness tears the e2e project down on the way out.
"""

import argparse
import json
import os
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request

# The repo root (two levels above e2e/) so `tools.key_budget_migration` imports when run directly.
_REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
if _REPO_ROOT not in sys.path:
    sys.path.insert(0, _REPO_ROOT)

from tools.key_budget_migration import api, apply as apply_command, plan as plan_command  # noqa: E402

DEFAULT_PROJECT = "key-migration-e2e"
DEFAULT_IMAGE = "ai-dial-core:key-migration-e2e"
DEFAULT_CORE_SERVICE = "core"
DEFAULT_CORE_PORT = 8080
DEFAULT_TOKEN_ENV = "DIAL_ADMIN_TOKEN"
HEALTH_TIMEOUT_SECONDS = 120

LIMITED_ROLE = "e2e-limited"
LIMITED_PROJECT = "E2E-Project"
SOLO_PROJECT = "E2E-Solo-Project"
# The file keys' synthetic secrets — the fixture's own, not a deployment's.
FILE_ID_SECRET = "e2e-file-id-key-secret"
FILE_HASH_SECRET = "e2e-file-hash-key-secret"


class StepFailure(SystemExit):
    """A hard failure that names its step (task 6.4)."""

    def __init__(self, step, message):
        super().__init__("e2e FAILED at %s: %s" % (step, message))


def _fail(step, message):
    raise StepFailure(step, message)


# -- compose introspection (task 6.1) ----------------------------------------

class ComposeRunner:
    def __init__(self, command, compose_dir, project):
        self.command = command.split()
        self.compose_dir = compose_dir
        self.project = project

    def _run(self, args, input_text=None, check=True):
        result = subprocess.run(self.command + args, cwd=self.compose_dir, input=input_text,
                                capture_output=True, text=True)
        if check and result.returncode != 0:
            _fail("compose", "%s failed: %s" % (" ".join(self.command + args), result.stderr.strip()))
        return result

    def config_json(self, compose_files):
        args = []
        for compose_file in compose_files:
            args += ["-f", compose_file]
        args += ["config", "--format", "json"]
        result = self._run(args)
        try:
            return json.loads(result.stdout)
        except ValueError as error:
            _fail("compose", "compose config did not return JSON: %s" % error)

    def up(self, compose_files, services):
        args = ["-p", self.project]
        for compose_file in compose_files:
            args += ["-f", compose_file]
        self._run(args + ["up", "-d"] + services)

    def restart(self, compose_files, services):
        args = ["-p", self.project]
        for compose_file in compose_files:
            args += ["-f", compose_file]
        self._run(args + ["restart"] + services)

    def down(self, compose_files):
        args = ["-p", self.project]
        for compose_file in compose_files:
            args += ["-f", compose_file]
        self._run(args + ["down", "-v", "--remove-orphans"], check=False)


def find_compose_files(compose_dir):
    for name in ("compose.yaml", "compose.yml", "docker-compose.yaml", "docker-compose.yml"):
        path = os.path.join(compose_dir, name)
        if os.path.exists(path):
            return [path]
    _fail("compose", "no compose file found in %s" % compose_dir)


def core_service(config, name):
    services = config.get("services") or {}
    if name not in services:
        _fail("compose", "the compose config has no '%s' service" % name)
    return services[name]


def published_host_ports(config):
    """Every host port the stack's compose publishes, as ``int`` host ports."""
    ports = set()
    for service in (config.get("services") or {}).values():
        for entry in service.get("ports") or []:
            host_port = _host_port_of(entry)
            if host_port is not None:
                ports.add(host_port)
    return ports


def _host_port_of(entry):
    if isinstance(entry, dict):
        published = entry.get("published")
        return int(published) if published is not None else None
    text = str(entry)
    # forms: "host:container", "ip:host:container", "container", "host:container/proto"
    text = text.split("/", 1)[0]
    parts = text.split(":")
    if len(parts) >= 2:
        candidate = parts[-2]
    else:
        candidate = parts[0]
    try:
        return int(candidate)
    except ValueError:
        return None


def core_base_url(config, service, container_port=DEFAULT_CORE_PORT):
    for entry in service.get("ports") or []:
        if isinstance(entry, dict):
            target = entry.get("target")
            host = entry.get("published")
            if str(target) == str(container_port) and host is not None:
                return "http://localhost:%s" % host
        else:
            text = str(entry).split("/", 1)[0]
            parts = text.split(":")
            if len(parts) >= 2 and parts[-1] == str(container_port):
                return "http://localhost:%s" % parts[-2]
    # fall back to any published port on the core service
    for entry in service.get("ports") or []:
        host = _host_port_of(entry)
        if host is not None:
            return "http://localhost:%d" % host
    _fail("compose", "the core service publishes no host port")


def core_config_mount(service, dynamic_config_path):
    """The mount target of the core service's dynamic-config volume, matched by its source."""
    wanted = os.path.normpath(os.path.abspath(dynamic_config_path))
    for volume in service.get("volumes") or []:
        source, target = _volume_source_target(volume)
        if source is None:
            continue
        # a bind source is relative to the compose dir; compare real paths when possible
        if os.path.normpath(os.path.abspath(source)) == wanted or source == dynamic_config_path:
            return target
    _fail("compose", "no mount of the core service has the dynamic config %s as its source"
          % dynamic_config_path)


def _volume_source_target(volume):
    if isinstance(volume, dict):
        return volume.get("source"), volume.get("target")
    text = str(volume)
    parts = text.split(":")
    if len(parts) < 2:
        return None, None
    return parts[0], parts[1]


def compose_service_names(config, service_name):
    """The service and the services it depends on, transitively — what to start."""
    services = config.get("services") or {}
    names = set()

    def visit(name):
        if name in names:
            return
        names.add(name)
        depends = (services.get(name) or {}).get("depends_on") or {}
        if isinstance(depends, dict):
            for dependency in depends:
                visit(dependency)
        elif isinstance(depends, list):
            for dependency in depends:
                visit(dependency)

    visit(service_name)
    return names


# -- fixture (task 6.3) ------------------------------------------------------

def build_fixture(dynamic_config):
    """The fixture config: the stack's config with the fixture keys and the e2e-limited role."""
    fixture = json.loads(json.dumps(dynamic_config))  # deep copy
    roles = fixture.setdefault("roles", {})
    roles[LIMITED_ROLE] = {"costLimit": {"day": 10, "month": 200}}
    fixture["keys"] = {
        FILE_ID_SECRET: {
            "id": "keys/platform/e2e-named-file-key",
            "project": LIMITED_PROJECT,
            "role": LIMITED_ROLE,
        },
        FILE_HASH_SECRET: {
            "project": LIMITED_PROJECT,
            "role": LIMITED_ROLE,
        },
    }
    return fixture


def fixture_key_body(project, role):
    return {"project": project, "role": role}


# -- the run (task 6.4) ------------------------------------------------------

class Harness:
    def __init__(self, args, credential):
        self.args = args
        self.header_name, self.header_value = credential
        self.compose = ComposeRunner(args.compose_command, args.compose_dir, args.project)
        self.compose_files = find_compose_files(args.compose_dir)
        self.config = self.compose.config_json(self.compose_files)
        self.core = core_service(self.config, args.core_service)
        self.container_port = args.core_port
        self.base_url = core_base_url(self.config, self.core, self.container_port)
        self.client = api.CoreClient(self.base_url, self.header_name, self.header_value)
        self.override_path = None
        self.fixture_path = None

    # 6.1 -- refuse while a port is taken, generate the override and fixture, start the stack

    def check_ports_free(self):
        for port in published_host_ports(self.config):
            if _is_listening(port):
                _fail("6.1 ports", "host port %d is already listening; stop the running stack first"
                      % port)

    def generate_override(self, mount_target):
        fixture = build_fixture(self._load_dynamic_config())
        self.fixture_path = os.path.join(self.args.work_dir, "aidial.config.json")
        with open(self.fixture_path, "w", encoding="utf-8") as stream:
            json.dump(fixture, stream, indent=2)
        override = {
            "services": {
                self.args.core_service: {
                    "image": self.args.image,
                    # replacing the mount at the same target: compose merges by target
                    "volumes": ["%s:%s" % (os.path.abspath(self.fixture_path), mount_target)],
                }
            }
        }
        self.override_path = os.path.join(self.args.work_dir, "compose-override.yaml")
        with open(self.override_path, "w", encoding="utf-8") as stream:
            json.dump(override, stream)  # JSON is valid YAML; avoids a YAML dependency

    def _load_dynamic_config(self):
        try:
            with open(self.args.dynamic_config, "r", encoding="utf-8") as stream:
                return json.load(stream)
        except (OSError, ValueError) as error:
            _fail("6.3 fixture", "cannot read the dynamic config %s: %s"
                  % (self.args.dynamic_config, error))

    def start(self, mount_target):
        services = sorted(compose_service_names(self.config, self.args.core_service))
        self.compose.up(self.compose_files + [self.override_path], services)

    def wait_healthy(self, step="6.1 health"):
        deadline = time.time() + HEALTH_TIMEOUT_SECONDS
        while time.time() < deadline:
            if self._health_ok():
                return
            time.sleep(2)
        _fail(step, "Core did not become healthy at %s within %ds"
              % (self.base_url, HEALTH_TIMEOUT_SECONDS))

    def _health_ok(self):
        try:
            with urllib.request.urlopen(self.base_url + "/health", timeout=5) as response:
                return response.status == 200
        except (urllib.error.URLError, OSError):
            return False

    # 6.4 -- the assertions, in order

    def step1_guard_is_real(self):
        # set the mode to off first: an unbound key write needs it (a key write in shadow requires a
        # budget), and the guard assertion below is then unconditional
        status, body = self._put_settings({"spendingLimits": {"mode": "off"}})
        if status != 200:
            _fail("6.4.1 settings", "could not set mode off, got %s: %s" % (status, body))
        status, body = self._put_settings({"spendingLimits": {"mode": "enforce"}})
        if status != 409:
            _fail("6.4.1 enforce guard", "expected 409 for enforce with unbound keys, got %s: %s"
                  % (status, body))
        # the body names the unbound keys (findEnforceBlocker -> findUnboundKeys): the id-carrying
        # file key by its canonical id's path element, the id-less one by its project phrase. No blob
        # keys exist yet (created in the next step), so the two file keys are the unbound set here.
        for needle in ("e2e-named-file-key", "E2E-Project"):
            if needle not in body:
                _fail("6.4.1 enforce guard",
                      "the 409 body does not name the unbound file key %r: %s" % (needle, body))

    def step2_create_blob_keys(self):
        # the writes KeyBudgetBindingApiTest performs: PUT /v1/keys/platform/<name>
        self._put_key("e2e-blob-key", fixture_key_body(LIMITED_PROJECT, LIMITED_ROLE))
        self._put_key("e2e-blob-solo-key", fixture_key_body(SOLO_PROJECT, LIMITED_ROLE))
        # e2e-blob-bound-key: hand-bound first — its policy PUT, then the key PUT carrying budget
        policy_path = "%s/key-e2e-blob-bound-key" % LIMITED_PROJECT
        self._put_policy(policy_path, plan_command.policy_body(10, 200))
        self._put_key("e2e-blob-bound-key", dict(
            fixture_key_body(LIMITED_PROJECT, LIMITED_ROLE),
            budget={"policy": policy_path, "costObject": LIMITED_PROJECT}))

    def step3_plan(self):
        document = plan_command.build_plan(self.client, self.base_url, self.fixture_path)
        derived = plan_command.derive_hash_name(FILE_HASH_SECRET, LIMITED_PROJECT)
        expected = {
            "e2e-named-file-key": "move",
            derived: "move",
            "e2e-blob-key": "bind",
            "e2e-blob-solo-key": "bind",
            "e2e-blob-bound-key": "already-bound",
        }
        entries = {entry["name"]: entry for entry in document["entries"]}
        for name, status in expected.items():
            if name not in entries:
                _fail("6.4.2 plan", "no entry named %s; got %s" % (name, sorted(entries)))
            if entries[name]["status"] != status:
                _fail("6.4.2 plan", "%s is %s, expected %s"
                      % (name, entries[name]["status"], status))
        if not entries["e2e-blob-solo-key"]["target"]["copyCounters"]:
            _fail("6.4.2 plan", "the sole key of its project should have copyCounters true")
        self.plan_path = os.path.join(self.args.work_dir, "key-migration-plan.json")
        # force: the harness owns this path and always writes the plan it just built — a re-run in a
        # dirty work_dir must not hit the writer's reviewed-plan guard
        plan_command.write_plan(document, self.plan_path, force=True)
        return document

    def step4_first_apply(self):
        # First apply: every id-less key and every key the API already owns binds; the id-bearing file
        # key's bind is refused 409 while the file entry still holds its id (E2), so the run exits 1
        # and the report names exactly that remaining key. The failing entry never stops the others.
        class Args:
            pass
        args = Args()
        args.out = self.plan_path
        args.file_config = self.fixture_path
        args.dry_run = False
        args.report_out = os.path.join(self.args.work_dir, "report.json")
        exit_code = apply_command.run(self.client, args)
        if exit_code != 1:
            _fail("6.4.3 first apply",
                  "the first apply should exit 1 (the id-bearing file key is refused until a rebuild), got %d"
                  % exit_code)
        with open(args.report_out, "r", encoding="utf-8") as stream:
            report = json.load(stream)
        rows = {row["name"]: row for row in report["entries"]}
        failed = rows.get("e2e-named-file-key")
        if failed is None or failed["outcome"] != "failed":
            _fail("6.4.3 first apply", "the id-bearing file key should be failed on the first apply: %s"
                  % rows.get("e2e-named-file-key"))
        if "held by a key of the file config" not in failed.get("reason", ""):
            _fail("6.4.3 first apply",
                  "the first apply's failure should be Core's id-held-by-file-key 409: %s"
                  % failed.get("reason"))
        for name in (plan_command.derive_hash_name(FILE_HASH_SECRET, LIMITED_PROJECT),
                     "e2e-blob-key", "e2e-blob-solo-key"):
            if rows.get(name, {}).get("outcome") != "bound":
                _fail("6.4.3 first apply", "%s should be bound on the first apply: %s"
                      % (name, rows.get(name)))
        unbound = {item["keyId"] for item in report["unboundKeys"]}
        if "keys/platform/e2e-named-file-key" not in unbound:
            _fail("6.4.3 first apply",
                  "the first apply should report the id-bearing file key unbound: %s" % sorted(unbound))
        return report

    def step5_rebuild(self):
        # A full config rebuild releases the file key's id to the moved blob key
        # (releaseFileKeyIdsHeldByBlobKeys). A restart is the deterministic trigger (no admin rebuild
        # endpoint exists); the periodic file-config reload would reach the same rebuild within its
        # interval.
        self.compose.restart(self.compose_files + [self.override_path], [self.args.core_service])
        self.wait_healthy(step="6.4.4 rebuild")

    def step6_bind_remaining(self):
        # Re-plan and re-apply: the id is now released, so the id-bearing file key's entry is a bind
        # (its name is occupied by the moved blob key, same identity), and the second apply binds it.
        document = plan_command.build_plan(self.client, self.base_url, self.fixture_path)
        # force: the documented two-pass sequence re-plans over the first plan deliberately (D9)
        plan_command.write_plan(document, self.plan_path, force=True)

        class Args:
            pass
        args = Args()
        args.out = self.plan_path
        args.file_config = self.fixture_path
        args.dry_run = False
        args.report_out = os.path.join(self.args.work_dir, "report2.json")
        exit_code = apply_command.run(self.client, args)
        if exit_code != 0:
            _fail("6.4.5 second apply", "the second apply exited %d; see the run report" % exit_code)
        with open(args.report_out, "r", encoding="utf-8") as stream:
            report = json.load(stream)
        if report["unboundKeys"]:
            _fail("6.4.5 second apply", "the closing report names unbound keys: %s" % report["unboundKeys"])
        for name in ("e2e-named-file-key", plan_command.derive_hash_name(FILE_HASH_SECRET, LIMITED_PROJECT),
                     "e2e-blob-key", "e2e-blob-solo-key"):
            record = self.client.get_key(name)
            if record is None:
                _fail("6.4.5 read", "no key at %s after the second apply" % name)
            if not record.get("budget"):
                _fail("6.4.5 read", "key %s carries no budget after the second apply" % name)
        return report

    def step7_idempotent(self):
        document = plan_command.build_plan(self.client, self.base_url, self.fixture_path)
        not_bound = [entry["name"] for entry in document["entries"]
                     if entry["status"] != "already-bound"]
        if not_bound:
            _fail("6.4.6 re-plan", "entries not already-bound on a re-run: %s" % not_bound)
        # write the fresh plan (every entry already-bound), then re-apply: it must write nothing
        plan_command.write_plan(document, self.plan_path, force=True)

        class Args:
            pass
        args = Args()
        args.out = self.plan_path
        args.file_config = self.fixture_path
        args.dry_run = False
        args.report_out = os.path.join(self.args.work_dir, "report3.json")
        exit_code = apply_command.run(self.client, args)
        if exit_code != 0:
            _fail("6.4.6 re-apply", "the re-apply exited %d" % exit_code)

    def step8_drop_file_entries(self):
        # The fixture's file entries stayed in place through the binds, deliberately — they hold the
        # id the rebuild releases. They are now dropped before the enforce switch: a Core that still
        # declares the migrated file keys does not start in enforce — the boot guard counts them
        # unbound, its overlap skip never firing at rebuild — on a Core before #2464, which is the
        # image this change's base builds (see design.md Risks / tasks 6.4 item 6: the file-config
        # cleanup is required before the enforce switch on a pre-#2464 Core, recommended with it).
        # The drop and the reload are this step (task 6.4 item 6, runbook "File-config cleanup").
        with open(self.fixture_path, "r", encoding="utf-8") as stream:
            fixture = json.load(stream)
        # one edit, never per-key: empty the keys map, everything else as it was
        fixture["keys"] = {}
        with open(self.fixture_path, "w", encoding="utf-8") as stream:
            json.dump(fixture, stream, indent=2)
        # reload Core so the new config is taken: a restart is the deterministic trigger the harness
        # already uses (no admin reload endpoint exists), and it reaches the same rebuild a periodic
        # file-config reload would within its interval.
        self.compose.restart(self.compose_files + [self.override_path], [self.args.core_service])
        self.wait_healthy(step="6.4.6 drop file entries")

    def step9_acceptance(self):
        status, body = self._put_settings({"spendingLimits": {"mode": "enforce"}})
        if status != 200:
            _fail("6.4.7 settings", "enforce should now answer 200, got %s: %s" % (status, body))
        # the restart is the point: checkUnboundKeys runs in every config build (MergedConfigStore), so
        # a restart in enforce proves the boot guard passes on the migrated config, not just the PUT
        self.compose.restart(self.compose_files + [self.override_path], [self.args.core_service])
        self.wait_healthy(step="6.4.7 restart")
        # the smoke-probe deployment with the hash-named file key, then the blob key
        for secret in (FILE_HASH_SECRET, "e2e-blob-key"):
            self._probe_chat(secret)

    def _probe_chat(self, secret):
        url = self.base_url + "/openai/deployments/%s/chat/completions" % self.args.probe_deployment
        request = urllib.request.Request(url, data=json.dumps({
            "messages": [{"role": "user", "content": "ping"}],
        }).encode("utf-8"), method="POST")
        request.add_header("Content-Type", "application/json")
        request.add_header("Api-Key", secret)
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                if response.status != 200:
                    _fail("6.4.7 probe", "probe got %s for %s" % (response.status, secret))
        except urllib.error.HTTPError as error:
            code = error.code
            if code in (401, 403, 404):
                _fail("6.4.7 probe", "probe failed with %d for a migrated key (401 auth / 403 "
                      "no_budget / 404 routing): %s" % (code, error.read().decode("utf-8", "replace")))
            _fail("6.4.7 probe", "probe got %d for %s (the probe upstream may not answer): %s"
                  % (code, secret, error.read().decode("utf-8", "replace")))
        except urllib.error.URLError as error:
            # the probe did not reach Core (connection refused, DNS, TLS, ...): a named step failure,
            # never a traceback
            _fail("6.4.7 probe", "the probe for %s did not reach Core: %s"
                  % (secret, error.reason if error.reason is not None else error))
        except OSError as error:
            # a timeout surfaces as a plain OSError/socket.timeout rather than a URLError
            _fail("6.4.7 probe", "the probe for %s did not complete: %s" % (secret, error))

    # -- admin API helpers

    def _put_settings(self, body):
        return self._raw("PUT", "/v1/settings/platform/global", body)

    def _put_key(self, name, body):
        # a key create must carry an explicit secret (Core: "Key.key must be provided explicitly");
        # the probes authenticate with the key name, so store the name as the secret.
        body = {"key": name, **body}
        status, response = self._raw("PUT", "/v1/keys/platform/" + api.encode_path(name), body)
        if status not in (200, 201):
            _fail("6.4 setup", "creating key %s got %s: %s" % (name, status, response))
        return response

    def _put_policy(self, path, body):
        status, response = self._raw("PUT", "/v1/policies/platform/" + api.encode_path(path), body)
        if status != 200:
            _fail("6.4 setup", "writing policy %s got %s: %s" % (path, status, response))
        return response

    def _raw(self, method, path, body):
        url = self.base_url + path
        request = urllib.request.Request(url, data=json.dumps(body).encode("utf-8"), method=method)
        request.add_header(self.header_name, self.header_value)
        request.add_header("Content-Type", "application/json")
        try:
            with urllib.request.urlopen(request, timeout=30) as response:
                return response.status, response.read().decode("utf-8", "replace")
        except urllib.error.HTTPError as error:
            return error.code, error.read().decode("utf-8", "replace")


def _is_listening(port):
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as probe:
        probe.settimeout(0.5)
        return probe.connect_ex(("127.0.0.1", port)) == 0


def build_parser():
    parser = argparse.ArgumentParser(
        prog="run_e2e.py",
        description="Run the key-migration tool against a local compose Core stack (acceptance gate).")
    parser.add_argument("--compose-dir", required=True,
                        help="the local stack's compose directory.")
    parser.add_argument("--dynamic-config", required=True,
                        help="the stack's dynamic config file (the one its core service mounts).")
    parser.add_argument("--probe-deployment", required=True,
                        help="a deployment the stack already serves and whose upstream answers.")
    parser.add_argument("--compose-command", default="docker compose",
                        help="the compose command (default 'docker compose').")
    parser.add_argument("--core-service", default=DEFAULT_CORE_SERVICE,
                        help="the compose service that runs Core (default core).")
    parser.add_argument("--core-port", type=int, default=DEFAULT_CORE_PORT,
                        help="Core's container port (default %d)." % DEFAULT_CORE_PORT)
    parser.add_argument("--image", default=DEFAULT_IMAGE,
                        help="the Core image the override pins (default %s)." % DEFAULT_IMAGE)
    parser.add_argument("--project", default=DEFAULT_PROJECT,
                        help="the e2e compose project (default %s)." % DEFAULT_PROJECT)
    parser.add_argument("--token-env", default=DEFAULT_TOKEN_ENV,
                        help="environment variable holding the admin token (default %s)." % DEFAULT_TOKEN_ENV)
    parser.add_argument("--api-key-env", default=None,
                        help="environment variable holding an admin API key.")
    parser.add_argument("--work-dir", default=None,
                        help="where to write the generated override, fixture and plan (default a temp dir).")
    parser.add_argument("--keep", action="store_true",
                        help="leave the e2e stack running (skip teardown).")
    return parser


def main(argv=None):
    import tempfile
    args = build_parser().parse_args(argv)
    if args.work_dir is None:
        args.work_dir = tempfile.mkdtemp(prefix="key-migration-e2e-")
    os.makedirs(args.work_dir, exist_ok=True)

    try:
        credential = api.resolve_credential(token_env=args.token_env, api_key_env=args.api_key_env)
    except api.NetworkError as error:
        _fail("prerequisites", str(error))

    harness = Harness(args, credential)
    compose_files = harness.compose_files
    override = None
    try:
        harness.check_ports_free()
        mount_target = core_config_mount(harness.core, args.dynamic_config)
        harness.generate_override(mount_target)
        override = harness.override_path
        harness.start(mount_target)
        harness.wait_healthy()
        harness.step1_guard_is_real()
        harness.step2_create_blob_keys()
        harness.step3_plan()
        harness.step4_first_apply()
        harness.step5_rebuild()
        harness.step6_bind_remaining()
        harness.step7_idempotent()
        harness.step8_drop_file_entries()
        harness.step9_acceptance()
        print("e2e PASSED")
        return 0
    finally:
        if not args.keep:
            harness.compose.down(compose_files + ([override] if override else []))


if __name__ == "__main__":
    sys.exit(main())
