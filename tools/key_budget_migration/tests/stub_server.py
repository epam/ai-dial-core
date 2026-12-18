"""A stub Core admin API on a loopback port, for the unit suites.

The suites prove what the tool sends and how it reacts to Core's answers without a real Core: a
route is a Python callable that returns the ``(status, body)`` Core would answer, and the stub
records every request so a test can assert the method, path, query, headers and body the tool used.
"""

import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse


class RecordedRequest:
    def __init__(self, method, path, query, headers, body):
        self.method = method
        self.path = path
        self.query = query
        self.headers = headers
        self.body = body

    def json(self):
        return json.loads(self.body) if self.body else None


class StubCore:
    """Registers routes and serves them from a background thread on an ephemeral loopback port."""

    def __init__(self):
        self._routes = {}
        self._prefix_routes = []
        self._extra_headers = []
        self.requests = []
        self._server = ThreadingHTTPServer(("127.0.0.1", 0), _make_handler(self))
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)
        self._thread.start()

    @property
    def base_url(self):
        host, port = self._server.server_address
        return "http://%s:%d" % (host, port)

    def route(self, method, path):
        """Decorate a handler ``f(request) -> (status, body)`` for ``method`` and ``path``."""

        def register(handler):
            self._routes[(method, path)] = handler
            return handler

        return register

    def route_headers(self, method, path, handler, headers):
        """A route whose response carries ``headers`` besides the JSON body (a redirect's Location)."""
        self._extra_headers.append(((method, path), headers))
        return self.route(method, path)(handler)

    def extra_headers_for(self, method, path):
        for (route_method, route_path), headers in self._extra_headers:
            if route_method == method and route_path == path:
                return headers
        return None

    def route_prefix(self, method, prefix, handler):
        """A handler for every path starting with ``prefix``; an exact route wins over it."""
        self._prefix_routes.append((method, prefix, handler))

    def handle(self, request):
        self.requests.append(request)
        handler = self._routes.get((request.method, request.path))
        if handler is None:
            handler = self._prefix_handler(request)
        if handler is None:
            return 404, {"error": "no stub route for %s %s" % (request.method, request.path)}
        return handler(request)

    def _prefix_handler(self, request):
        best = None
        best_length = -1
        for method, prefix, handler in self._prefix_routes:
            if request.method == method and request.path.startswith(prefix) and len(prefix) > best_length:
                best = handler
                best_length = len(prefix)
        return best

    def requests_for(self, method, path):
        return [r for r in self.requests if r.method == method and r.path == path]

    def close(self):
        self._server.shutdown()
        self._server.server_close()


def _make_handler(stub):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):  # keep the test output clean
            pass

        def _dispatch(self, method):
            length = int(self.headers.get("Content-Length") or 0)
            body = self.rfile.read(length).decode("utf-8") if length else ""
            parsed = urlparse(self.path)
            query = {key: values[0] for key, values in parse_qs(parsed.query).items()}
            request = RecordedRequest(method, parsed.path, query, dict(self.headers), body)
            try:
                status, payload = stub.handle(request)
            except Exception as error:  # a broken stub route is a test bug, surface it as a 500
                status, payload = 500, {"error": repr(error)}
            encoded = json.dumps(payload).encode("utf-8") if not isinstance(payload, (str, bytes)) else \
                (payload.encode("utf-8") if isinstance(payload, str) else payload)
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(encoded)))
            for name, value in (stub.extra_headers_for(request.method, request.path) or {}).items():
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(encoded)

        def do_GET(self):
            self._dispatch("GET")

        def do_PUT(self):
            self._dispatch("PUT")

        def do_POST(self):
            self._dispatch("POST")

        def do_DELETE(self):
            self._dispatch("DELETE")

    return Handler
