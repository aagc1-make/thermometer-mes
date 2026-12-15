"""Internal client for the disposable Docker regression network."""
import json
import os
import sys
import time
from urllib.request import Request, urlopen


def require(value, message):
    if not value:
        raise RuntimeError(message)


def call(path, method="GET", base="http://backend:8080", data=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    body = json.dumps(data).encode() if data is not None else None
    with urlopen(Request(base + path, method=method, headers=headers, data=body), timeout=12) as response:
        result = json.load(response)
    require(result.get("code") == 200, f"{path} {result.get('code')} {result.get('msg')}")
    return result


def opt(path, method="GET"):
    return call("/mes/optimization/" + path, method)["data"]


token = None
stage = sys.argv[1]
if stage == "ready":
    for host in sys.argv[2:]:
        for retry in range(90):
            try:
                call("/mes/optimization/health", base=f"http://{host}:8080")
                break
            except (OSError, RuntimeError):
                if retry == 89:
                    raise
                time.sleep(1)
        print("PASS ready", host, flush=True)
    sys.exit()

token = call("/login", "POST", data={"username": "admin", "password": os.environ["MES_TEST_PASSWORD"]})["token"]
if stage == "scheduled":
    path = "/mes/optimization/graph/reconcile"
    before = call(path)["data"]["checkedAt"]
    for _ in range(45):
        time.sleep(2)
        report = call(path, base="http://backend2:8080")["data"]
        if int(report.get("checkedAt", 0)) > int(before) and report["status"] == "MATCH":
            print("PASS scheduled graph reconciliation across instances")
            sys.exit()
    raise RuntimeError("Scheduled reconciliation did not produce a new MATCH")
if stage in ("paused", "restored"):
    for attempt in range(10):
        opt("db/replica/check", "POST")
        replica = opt("alert/check", "POST")["replica"]
        if replica["triggered"] == (stage == "paused") and len(replica.get("nodes", {})) == 2:
            break
        time.sleep(1)
    else:
        raise RuntimeError("Replica alert did not transition: " + stage)
    print("PASS replica", stage, replica["triggered"])
    sys.exit()

require(stage == "smoke", "unknown test stage")
for attempt in range(20):
    try:
        with urlopen("http://frontend/", timeout=10) as response:
            html = response.read()
            require(b'id="app"' in html or b"id=app" in html, "SPA entry missing")
        break
    except OSError:
        if attempt == 19:
            raise
        time.sleep(1)
upstreams = set()
for attempt in range(60):
    if attempt and attempt % 3 == 0:
        time.sleep(1)
    request = Request("http://frontend/prod-api/mes/optimization/health")
    with urlopen(request, timeout=10) as response:
        upstream = response.getheader("X-Upstream")
        require(upstream and "," not in upstream and json.load(response)["code"] == 200, "nginx retry/error")
        upstreams.add(upstream)
        if len(upstreams) == 3:
            break
require(len(upstreams) == 3, f"Expected three upstreams, got {len(upstreams)}")
print("PASS nginx, SPA, 3 backends")
for _ in range(15):
    db = opt("db/routing")
    master = db["master"]["host"]
    replicas = {item["host"] for item in db["slaveReads"]}
    if len(replicas) == 2 and master not in replicas:
        break
    time.sleep(1)
else:
    raise RuntimeError("Both replicas required")
require(master == db["transactionRead"]["host"] == db["forUpdate"]["host"], "transaction escaped master")
require(opt("mq/config")["mqEnabled"] is True, "MQ disabled")
print("PASS primary, replicas, transactions, MQ")
full = opt("screen/production")
fields = {"workorder": {"woTotal", "woDone"}, "feedback": {"rate", "unq"},
          "stock": {"stock", "stockWh"}, "machinery": {"machTotal", "machRun", "machRate"}}
for parts in ["workorder", "feedback", "stock", "machinery", "stock,feedback"]:
    snapshot = opt("screen/production?sections=" + parts)
    expected = set().union(*(fields[name] for name in parts.split(",")))
    require(set(snapshot["kpi"]) == expected, parts + " unexpected KPI keys")
    require(all(snapshot["kpi"][key] == full["kpi"][key] for key in expected), "KPI mismatch " + parts)
    for name, key in [("workorder", "workorders"), ("feedback", "trend"), ("machinery", "machines")]:
        require((key in snapshot) == (name in parts), "unexpected chart " + key)
        if key in snapshot:
            require(snapshot[key] == full[key], "chart mismatch " + key)
print("PASS screen: full + 4 individual sections + combined sections")
call("/mes/dv/machinery/list?machineryCode=P2-ALERT-" + str(time.time_ns()))
checks = opt("alert/check", "POST")
for name in ("httpLatency", "cacheHitRate"):
    require(checks[name]["triggered"], f"{name} did not trigger: {checks[name]}")
require("latency" in opt("monitor/metrics")["http"], "missing latency window")
require(opt("alert/status")["lastCheck"]["checkedAt"] == checks["checkedAt"], "alert snapshot missing")
print("PASS latency, cache alarms, metric window")
