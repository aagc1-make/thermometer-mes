"""Disposable P2 lab only. Verify equal counts cannot hide a reversed business edge."""
import argparse
import base64
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import time
import urllib.request


def probe(credentials):
    def post(url, body, auth=None):
        headers = {"Content-Type": "application/json"}
        if auth:
            headers["Authorization"] = auth
        req = urllib.request.Request(url, json.dumps(body).encode(), headers)
        with urllib.request.urlopen(req, timeout=90) as response:
            return json.load(response)

    base = "http://backend:8080"
    session = post(base + "/login", credentials["login"])
    if not session.get("token"):
        raise RuntimeError("Lab login failed. Check MES_TEST_PASSWORD and the disposable lab captcha setting.")
    bearer = "Bearer " + session["token"]
    basic = "Basic " + base64.b64encode(credentials["neo"].encode()).decode()
    marker = secrets.token_hex(16)

    def api(action):
        for _ in range(30):
            result = post(base + "/mes/optimization/graph/" + action, {}, bearer)
            data = result.get("data") or {}
            if result.get("code") != 200:
                if "正在同步" not in result.get("msg", ""):
                    raise RuntimeError("Graph API failed: " + str(result.get("msg")))
            elif data.get("status") not in ("BUSY", "PENDING"):
                return data
            time.sleep(1)
        raise RuntimeError("Timed out waiting for graph synchronization")

    def cypher(statement):
        response = post("http://neo4j:7474/db/neo4j/query/v2",
                        {"statement": statement, "parameters": {"marker": marker}}, basic)
        if response.get("errors"):
            raise RuntimeError(response["errors"][0]["code"])
        return response["data"]["values"]

    def check(status):
        data = api("reconcile")
        if data.get("status") != status or data.get("reconciled") != (status == "MATCH"):
            raise RuntimeError(f"Expected {status}, got {data}")
        if data["mysqlCounts"] != data["neo4jCounts"] or data["mysqlRelations"] != data["neo4jRelations"]:
            raise RuntimeError("This test requires unchanged node and relationship counts")
        expected = 1 if status == "DIFF" else 0
        if int(data["missing"]) != expected or int(data["extra"]) != expected:
            raise RuntimeError(f"Unexpected differences: {data}")
        print(f"PASS {status}: missing={data['missing']} extra={data['extra']} "
              f"elapsedMs={data['elapsedMs']}", flush=True)
        return data

    api("import")
    before = check("MATCH")
    kinds = ("OF_ITEM", "PRODUCES_ITEM", "PRODUCES_BATCH", "HAS_OQC", "HAS_SHIPMENT",
             "INSPECTS_ITEM", "GENERATES_WORKORDER")
    kind = next((name for name in kinds if int(before["mysqlRelations"].get(name, 0)) > 0), None)
    if not kind:
        raise RuntimeError("No business relationship available in the test dataset")
    try:
        changed = cypher(f"MATCH (a)-[r:{kind}]->(b) WHERE any(l IN labels(a) WHERE l STARTS WITH 'Mes') "
                         "AND any(l IN labels(b) WHERE l STARTS WITH 'Mes') WITH a, b, r LIMIT 1 "
                         f"DELETE r CREATE (b)-[:{kind} {{probe:$marker}}]->(a) RETURN a.code, b.code")
        if len(changed) != 1:
            raise RuntimeError("Could not reverse one edge")
        diff = check("DIFF")
        a, b = changed[0]
        samples = {(s["reason"], s["code"], s["relation"], s["targetCode"]) for s in diff["samples"]}
        if samples != {("MISSING", a, kind, b), ("EXTRA", b, kind, a)}:
            raise RuntimeError("The reported edge identities did not match the reversed edge")
    finally:
        cypher(f"MATCH (b)-[r:{kind} {{probe:$marker}}]->(a) DELETE r MERGE (a)-[:{kind}]->(b)")
    check("MATCH")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--lab", required=True, help="Generated disposable mes-p2-…-lab Compose file")
    args = parser.parse_args()
    password = os.environ.get("MES_TEST_PASSWORD")
    if not password:
        raise RuntimeError("Set MES_TEST_PASSWORD for this lab")
    config = json.loads(subprocess.check_output(
        ["docker", "compose", "-f", args.lab, "config", "--format", "json"], text=True))
    name = config["name"]
    network = config["networks"]["default"]
    services = config["services"]
    backend = services["backend"]["environment"]
    neo = services["neo4j"]
    if (not re.fullmatch(r"mes-p2-(?:[a-z0-9-]+-)?lab", name) or not network.get("internal")
            or network.get("name") != name + "_default" or network.get("external")
            or neo.get("volumes") or not services["mysql-master"].get("tmpfs")
            or backend.get("MES_NEO4J_URL") != "http://neo4j:7474"
            or not backend.get("MES_DB_URL", "").startswith("jdbc:mysql://mysql-master:3306/")):
        raise RuntimeError("Only a disposable P2 lab with ephemeral storage is supported")
    credentials = {"login": {"username": os.environ.get("MES_TEST_USER", "admin"), "password": password},
                   "neo": neo["environment"]["NEO4J_AUTH"].replace("/", ":", 1)}
    # No credential is written into a process argument, generated file or test report.
    subprocess.run(["docker", "run", "--rm", "-i", "--network", network["name"], "python:3.10",
                    "python", "-c", Path(__file__).read_text(encoding="utf-8")],
                   input=json.dumps(credentials), text=True, check=True)


if __name__ == "__main__":
    if sys.argv[0] == "-c":
        probe(json.load(sys.stdin))
    else:
        main()
