"""Isolated gateway integration tests. Run with NGINX_BINARY pointing to nginx."""

import http.client
import json
import os
from pathlib import Path
import shutil
import socket
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import subprocess
import threading
import time
import unittest
import uuid


HERE = Path(__file__).resolve().parent


class Backend(BaseHTTPRequestHandler):
    def do_GET(self):
        body = json.dumps({
            "path": self.path,
            "xff": self.headers.get("X-Forwarded-For"),
            "forwarded": self.headers.get("Forwarded"),
        }).encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, format, *args):
        pass


class CustomerBackend(Backend):
    def do_GET(self):
        body = b"customer-service"
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


class GatewayTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        binary = os.environ.get("NGINX_BINARY")
        if not binary:
            raise RuntimeError("Set NGINX_BINARY to an nginx executable")
        cls.binary = str(Path(binary).resolve())
        cls.root = HERE / ("test-run-" + uuid.uuid4().hex)
        (cls.root / "conf").mkdir(parents=True)
        (cls.root / "logs").mkdir()
        (cls.root / "temp").mkdir()
        cls.backend = ThreadingHTTPServer(("127.0.0.1", 0), Backend)
        cls.thread = threading.Thread(target=cls.backend.serve_forever, daemon=True)
        cls.thread.start()
        cls.customer_backend = ThreadingHTTPServer(("127.0.0.1", 0), CustomerBackend)
        cls.customer_thread = threading.Thread(target=cls.customer_backend.serve_forever, daemon=True)
        cls.customer_thread.start()
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            cls.port = sock.getsockname()[1]
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            cls.customer_port = sock.getsockname()[1]
        config = (HERE / "nginx.conf").read_text(encoding="utf-8")
        config = config.replace("listen 80;", f"listen 127.0.0.1:{cls.port};")
        config = config.replace("http://activity-service:8080/", f"http://127.0.0.1:{cls.backend.server_port}/")
        (cls.root / "conf" / "gateway.conf").write_text(config, encoding="utf-8")
        customer_config = (HERE / "customer-nginx.conf").read_text(encoding="utf-8")
        customer_config = customer_config.replace("listen 80;", f"listen 127.0.0.1:{cls.customer_port};")
        customer_config = customer_config.replace("http://customer-service:8080",
                                                  f"http://127.0.0.1:{cls.customer_backend.server_port}")
        (cls.root / "conf" / "customer-gateway.conf").write_text(customer_config, encoding="utf-8")
        (cls.root / "conf" / "nginx.conf").write_text(
            "daemon off;\nworker_processes 1;\nevents { worker_connections 1024; }\n"
            "http { include gateway.conf; include customer-gateway.conf; }\n", encoding="utf-8"
        )
        cls.args = [cls.binary, "-p", str(cls.root) + os.sep, "-c", "conf\\nginx.conf" if os.name == "nt" else "conf/nginx.conf"]
        try:
            subprocess.run(cls.args + ["-t"], check=True, timeout=15)
            cls.process = subprocess.Popen(cls.args)
            for _ in range(100):
                try:
                    with socket.create_connection(("127.0.0.1", cls.port), timeout=0.1):
                        break
                except OSError:
                    time.sleep(0.05)
            else:
                raise RuntimeError("nginx did not start")
        except BaseException:
            cls.tearDownClass()
            raise

    @classmethod
    def tearDownClass(cls):
        if hasattr(cls, "args"):
            subprocess.run(cls.args + ["-s", "quit"], capture_output=True, timeout=15)
        if hasattr(cls, "process"):
            try:
                cls.process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                cls.process.kill()
                cls.process.wait(timeout=10)
        if hasattr(cls, "backend"):
            cls.backend.shutdown()
            cls.backend.server_close()
        if hasattr(cls, "customer_backend"):
            cls.customer_backend.shutdown()
            cls.customer_backend.server_close()
        shutil.rmtree(cls.root)

    def request(self, path, source, headers=None, customer=False):
        conn = http.client.HTTPConnection(
            "127.0.0.1", self.customer_port if customer else self.port,
            timeout=5, source_address=(source, 0)
        )
        try:
            conn.request("GET", path, headers=headers or {})
            response = conn.getresponse()
            return response.status, dict(response.getheaders()), response.read()
        finally:
            conn.close()

    def assert_activities_exhausted(self, ip, start):
        accepted = 100
        while accepted < 150:
            status, headers, _ = self.request("/activities/id", ip)
            if status == 429:
                self.assertEqual("1", headers["Retry-After"])
                self.assertLessEqual(accepted, 101 + int((time.monotonic() - start) * 100 / 60))
                return
            self.assertEqual(200, status)
            accepted += 1
        self.fail("activities quota was not exhausted")

    def test_auth_burst_spoofing_and_recovery(self):
        ip = "127.0.0.2"
        for i in range(10):
            status, _, _ = self.request("/auth/token", ip, {"X-Forwarded-For": f"198.51.100.{i}"})
            self.assertEqual(200, status)
        status, headers, _ = self.request("/auth/token?x=1", ip, {"X-Forwarded-For": "203.0.113.1"})
        self.assertEqual(429, status)
        self.assertEqual("6", headers["Retry-After"])
        self.assertEqual(200, self.request("/auth/token", "127.0.0.3")[0])
        time.sleep(6.2)
        self.assertEqual(200, self.request("/auth/token", ip)[0])

    def test_activities_burst_and_unlimited_routes(self):
        ip = "127.0.0.4"
        start = time.monotonic()
        for i in range(100):
            self.assertEqual(200, self.request("/activities" if i % 2 else "/activities/all", ip)[0])
        self.assert_activities_exhausted(ip, start)
        for path in ("/actuator/health", "/swagger-ui/index.html", "/v3/api-docs", "/activities-other"):
            for _ in range(12):
                self.assertEqual(200, self.request(path, ip)[0])
        self.assertEqual(200, self.request("/auth/token", ip)[0])

    def test_normalized_paths_and_forwarding(self):
        ip = "127.0.0.5"
        paths = ("/auth//token", "/other/../auth/token", "/%61uth/%74oken",
                 "/auth;matrix=x/token;matrix=y", "/auth/token/")
        for path in paths * 2:
            self.assertEqual(200, self.request(path, ip)[0], path)
        self.assertEqual(429, self.request("/auth/token", ip)[0])
        ip = "127.0.0.6"
        start = time.monotonic()
        paths = ("/%61ctivities", "//activities/all", "/x/../activities",
                 "/activities;matrix=x/all", "/activities%2Fall")
        for path in paths * 20:
            self.assertEqual(200, self.request(path, ip)[0], path)
        self.assert_activities_exhausted(ip, start)
        status, _, body = self.request("/other/../hello", "127.0.0.7", {
            "X-Forwarded-For": "203.0.113.1", "Forwarded": "for=203.0.113.1"
        })
        self.assertEqual(200, status)
        self.assertEqual({"path": "/hello", "xff": "127.0.0.7", "forwarded": None}, json.loads(body))

    def test_customer_routing_and_rate_limit(self):
        ip = "127.0.0.8"
        start = time.monotonic()
        for path in ("/customers", "/customers/123", "/customers/operations/abc",
                     "/%63ustomers", "/customers;v=1/123") * 20:
            status, _, body = self.request(path, ip, customer=True)
            self.assertEqual(200, status, path)
            self.assertEqual(b"customer-service", body)
        for _ in range(50):
            status, headers, _ = self.request("/customers/123", ip, customer=True)
            if status == 429:
                self.assertEqual("1", headers["Retry-After"])
                self.assertLessEqual(time.monotonic() - start, 30)
                break
            self.assertEqual(200, status)
        else:
            self.fail("customer quota was not exhausted")
        self.assertEqual(404, self.request("/customers-other", ip, customer=True)[0])

    def test_gateways_do_not_forward_each_others_routes(self):
        self.assertEqual(404, self.request("/customers/123", "127.0.0.9")[0])
        self.assertEqual(404, self.request("/activities", "127.0.0.9", customer=True)[0])


if __name__ == "__main__":
    unittest.main()
