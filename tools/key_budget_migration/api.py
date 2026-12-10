"""Core's admin API client: the HTTP calls ``plan`` and ``apply`` make (design D3, D9, D13).

Only the standard library is used, so the tool runs on a deployment host or a laptop without an
install step. Credentials never reach the command line or the plan file: the token is read from an
environment variable and sent as a header (``Authorization: Bearer`` by default, ``api-key`` for a
deployment that admits an admin API key). A 4xx carries Core's message, which the summary prints
verbatim; a network failure is raised as a :class:`NetworkError` so the caller can fail one entry
rather than the whole run.
"""

import json
import os
import urllib.error
import urllib.parse
import urllib.request

# How long a single HTTP call may take. Generous: an admin write on a large deployment can be slow.
DEFAULT_TIMEOUT_SECONDS = 30.0
# The one migrate POST moves the whole file-key corpus server-side in a single call (D9), so it gets
# a wider budget than an ordinary read or write.
MIGRATE_TIMEOUT_SECONDS = 300.0


class ApiError(Exception):
    """Core answered a non-2xx status. ``body`` is Core's message, kept whole for the summary."""

    def __init__(self, status, body):
        self.status = status
        self.body = body
        super().__init__("HTTP %s: %s" % (status, body))


class NetworkError(Exception):
    """The call did not reach Core, or no answer came back. A failed entry, not a crash."""


def resolve_credential(token_env="DIAL_ADMIN_TOKEN", api_key_env=None, environ=None):
    """Return the ``(header_name, header_value)`` pair Core authenticates the tool with.

    ``api_key_env`` switches the header to ``api-key``; otherwise the token is sent as
    ``Authorization: Bearer``. Raises :class:`NetworkError` when the named variable is unset, so the
    caller reports the missing credential the same way it reports a failed call.
    """
    environ = os.environ if environ is None else environ
    if api_key_env:
        value = environ.get(api_key_env)
        if not value:
            raise NetworkError("environment variable %s is not set" % api_key_env)
        return "api-key", value
    value = environ.get(token_env)
    if not value:
        raise NetworkError("environment variable %s is not set" % token_env)
    return "Authorization", "Bearer " + value


def encode_path(path):
    """Percent-encode each segment of an admin API path, keeping the ``/`` separators.

    Names reach the API percent-encoded because ``ConfigPostProcessor.ENTITY_NAME_PATTERN`` allows
    characters (``[``, ``]``) that are reserved in a URL path.
    """
    return "/".join(urllib.parse.quote(segment, safe="") for segment in path.split("/"))


def _decode(raw):
    text = raw.decode("utf-8", "replace")
    if not text:
        return None
    try:
        return json.loads(text)
    except ValueError:
        return text


class CoreClient:
    """The admin API, at ``base_url``, with one credential header."""

    def __init__(self, base_url, header_name, header_value, timeout=DEFAULT_TIMEOUT_SECONDS):
        self.base_url = base_url.rstrip("/")
        self.header_name = header_name
        self.header_value = header_value
        self.timeout = timeout

    def _call(self, method, path, body=None, query=None, timeout=None):
        """Return ``(status, decoded_body)`` for a 2xx answer; raise on anything else."""
        url = self.base_url + path
        if query:
            url += "?" + urllib.parse.urlencode(query)
        data = json.dumps(body).encode("utf-8") if body is not None else None
        request = urllib.request.Request(url, data=data, method=method)
        request.add_header(self.header_name, self.header_value)
        if data is not None:
            request.add_header("Content-Type", "application/json")
        try:
            with urllib.request.urlopen(request, timeout=timeout or self.timeout) as response:
                return response.status, _decode(response.read())
        except urllib.error.HTTPError as error:
            raise ApiError(error.code, error.read().decode("utf-8", "replace"))
        except urllib.error.URLError as error:
            raise NetworkError(str(error.reason if error.reason is not None else error))
        except OSError as error:
            raise NetworkError(str(error))

    def _get_optional(self, path):
        """A GET whose 404 means "absent", returned as ``None``."""
        try:
            return self._call("GET", path)[1]
        except ApiError as error:
            if error.status == 404:
                return None
            raise

    # -- discovery (D3) ----------------------------------------------------

    def list_key_names(self, limit=1000):
        """Every key name in the ``platform`` bucket, following ``nextToken`` (design D3).

        Recursive, so a key under a folder is still listed; the ``name`` field of each item is the
        path element the key read takes.
        """
        names = []
        token = None
        while True:
            query = {"recursive": "true", "limit": str(limit)}
            if token:
                query["token"] = token
            listing = self._call("GET", "/v1/metadata/keys/platform/", query=query)[1]
            for item in (listing or {}).get("items", []):
                name = item.get("name")
                if name:
                    names.append(name)
            token = (listing or {}).get("nextToken")
            if not token:
                return names

    def get_key(self, name):
        """The key record's readable fields, or ``None`` when absent. Secret and id are never returned."""
        return self._get_optional("/v1/keys/platform/" + encode_path(name))

    def get_role(self, name):
        """The role record from the merged config, or ``None`` when absent."""
        return self._get_optional("/v1/roles/platform/" + encode_path(name))

    def get_file_role(self, name):
        """The role record as the deployment's file declares it, or ``None`` when absent (D3)."""
        return self._get_optional("/v1/admin/config/file/roles/" + encode_path(name))

    def get_policy(self, path):
        """The policy stored at ``path``, or ``None`` when the path is empty (D2, D4)."""
        return self._get_optional("/v1/policies/platform/" + encode_path(path))

    # -- writes (D9, D10) --------------------------------------------------

    def put_policy(self, path, body):
        """Upsert the policy at ``path`` with ``body``; raises :class:`ApiError` on refusal (D4)."""
        self._call("PUT", "/v1/policies/platform/" + encode_path(path), body=body)

    def migrate_keys(self):
        """Move every file key to the blob plane (design D9). Returns the ``results`` list."""
        response = self._call("POST", "/v1/admin/config/file/migrate", body={"types": ["keys"]},
                              timeout=MIGRATE_TIMEOUT_SECONDS)[1]
        return (response or {}).get("results", [])

    def put_key(self, name, body, copy_counters=False):
        """Write the key at ``name``; ``?copyCounters=true`` when the plan says (D8, D9)."""
        query = {"copyCounters": "true"} if copy_counters else None
        self._call("PUT", "/v1/keys/platform/" + encode_path(name), body=body, query=query)
