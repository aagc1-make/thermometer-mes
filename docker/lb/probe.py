"""Runs only inside disposable test containers on the comparison network."""
import collections
import concurrent.futures
import http.client
import http.server
import json
import math
import sys
import time

# Nginx hashes the first three octets of IPv4. Use real loopback addresses
# from different /24s in the proxy's own network namespace.
CLIENTS = [f"127.0.{i}.1" for i in range(1, 13)]
SAMPLES = 20


class Backend(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path != "/probe":
            self.send_error(404)
            return
        time.sleep(0.080 if sys.argv[1] == "backend3" else 0.010)
        self.send_response(200)
        self.end_headers()
        self.wfile.write(sys.argv[1].encode())

    def log_message(self, *args):
        pass


def request(ip):
    conn = http.client.HTTPConnection("127.0.0.1", 80, timeout=3, source_address=(ip, 0))
    start = time.monotonic()
    try:
        conn.request("GET", "/prod-api/probe")
        response = conn.getresponse()
        node = response.read().decode()
        if response.status != 200 or node not in ("backend", "backend2", "backend3"):
            raise RuntimeError(f"Unexpected response {response.status}: {node[:100]}")
        upstream = response.getheader("X-Upstream", "")
        if not upstream or "," in upstream:
            raise RuntimeError(f"Missing upstream or request retried: {upstream}")
        return node, (time.monotonic() - start) * 1000
    finally:
        conn.close()


def measure(ip):
    return [request(ip) for _ in range(SAMPLES)]


def compare():
    # Allow container DNS resolution before starting the measured workload.
    for _ in range(50):
        try:
            request(CLIENTS[0])
            break
        except (OSError, RuntimeError):
            time.sleep(0.2)
    else:
        raise RuntimeError("Nginx did not become ready")
    with concurrent.futures.ThreadPoolExecutor(len(CLIENTS)) as pool:
        start = time.monotonic()
        groups = list(pool.map(measure, CLIENTS))
        elapsed = time.monotonic() - start
    counts = collections.Counter(node for group in groups for node, _ in group)
    times = sorted(ms for group in groups for _, ms in group)
    sticky = sum(len({node for node, _ in group}) == 1 for group in groups)
    print(json.dumps(dict(counts=counts, sticky=sticky, rps=len(times) / elapsed,
                          p95=times[math.ceil(len(times) * .95) - 1])))


if __name__ == "__main__":
    if sys.argv[1] == "client":
        compare()
    else:
        http.server.ThreadingHTTPServer.request_queue_size = 64
        http.server.ThreadingHTTPServer(("0.0.0.0", 8080), Backend).serve_forever()
