"""Launch a disposable MES stack, run regression checks and remove its volumes."""
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
TESTS = ROOT / "scripts/tests"
JAR = ROOT / "backend/ktg-mes/ktg-admin/target/ktg-admin.jar"
DIST = ROOT / "ktg-mes-ui/dist"
NODES = ["backend", "backend2", "backend3"]


def run(*cmd, stdin=None, capture=False, env=None):
    result = subprocess.run(cmd, cwd=ROOT, input=stdin, text=True, env=env, check=True,
                            stdout=subprocess.PIPE if capture else None)
    return result.stdout.strip() if capture else None


def config(name):
    # Keep personal .env overrides, webhooks and credentials out of the ephemeral lab.
    env = {k: v for k, v in os.environ.items()
           if k in ("PATH", "HOME", "USERPROFILE", "SYSTEMROOT", "SystemRoot", "TMPDIR", "TEMP")
           or k.startswith("DOCKER_")}
    source = json.loads(run("docker", "compose", "-f", "docker-compose.yml", "--env-file",
                            ".env.example", "config", "--format", "json", capture=True, env=env))
    names = ["redis", "rabbitmq", "memcached", "neo4j", "frontend",
             "mysql-master", "mysql-slave1", "mysql-slave2"] + NODES
    services = {key: source["services"][key] for key in names}
    for key, service in services.items():
        for field in ("container_name", "ports", "restart", "networks", "build", "pull_policy", "depends_on"):
            service.pop(field, None)
        service["volumes"] = [m for m in service.get("volumes", []) if m["type"] == "bind" and key.startswith("mysql-")]
        if key.startswith("mysql-"):
            service["tmpfs"] = ["/var/lib/mysql:size=600m"]
            if key != "mysql-master":
                service["depends_on"] = {"mysql-master": {"condition": "service_healthy"}}
        if key in NODES:
            service.pop("healthcheck", None)
            service.update(image="eclipse-temurin:21-jre", working_dir="/app",
                           command=["java", "-Xmx540m", "-jar", "/app/app.jar"],
                           volumes=[f"{JAR}:/app/app.jar:ro"])
            service["environment"].update(MINIO_ENABLED="false", MES_LOG_PEERS="",
                MES_ALERT_ENABLED="false", MES_ALERT_HTTP_SLOW_MS="1", MES_ALERT_HTTP_SLOW_COUNT="1",
                MES_ALERT_CACHE_MIN_LOOKUPS="1", MES_ALERT_CACHE_HIT_RATE="1",
                MES_GRAPH_RECONCILE_INTERVAL_MS="10000")
    services["backend"]["depends_on"] = {k: {"condition": "service_healthy"} for k in ("redis", "mysql-master")}
    neo = services["neo4j"]["environment"]
    neo.pop("NEO4J_PLUGINS", None)
    neo.update(NEO4J_server_memory_heap_max__size="420m", NEO4J_server_memory_pagecache_size="128m")
    services["frontend"].update(image="nginx:1.27-alpine", volumes=[
        f"{DIST}:/usr/share/nginx/html:ro",
        f"{ROOT}/docker/frontend/nginx.conf:/etc/nginx/conf.d/default.conf:ro",
        f"{ROOT}/docker/frontend/25-mes-lb.sh:/docker-entrypoint.d/25-mes-lb.sh:ro"])
    return {"name": name, "services": services, "networks": {"default": {"internal": True}}}


def main():
    if not JAR.is_file() or not (DIST / "index.html").is_file():
        sys.exit("请先构建 ktg-admin.jar 与 ktg-mes-ui/dist，详见 perf/p2-integration.md")
    name = "mes-p2-" + secrets.token_hex(5) + "-lab"
    print("Disposable project:", name, flush=True)
    with tempfile.TemporaryDirectory(prefix=name) as directory:
        path = Path(directory) / "compose.json"
        path.write_text(json.dumps(config(name)), encoding="utf-8")
        compose = ["docker", "compose", "-p", name, "-f", str(path)]
        client = ["docker", "run", "--rm", "-i", "--network", name + "_default",
                  "-e", "MES_TEST_PASSWORD", "python:3.10", "python", "-"]
        # Matches only the seed account inside this private, portless test stack.
        env = dict(os.environ, MES_TEST_PASSWORD="admin123")
        env.pop("MES_REGRESSION_TOKEN", None)
        env.pop("MES_TEST_USER", None)
        env.pop("COMPOSE_PROJECT_NAME", None)

        def sql(query, node="mysql-master"):
            return run(*compose, "exec", "-T", node, "sh", "-c",
                       'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -N -uroot', stdin="USE j2eedb;\n" + query, capture=True)

        def redis(*args):
            return run(*compose, "exec", "-T", "redis", "redis-cli", "--raw", *args, capture=True)

        def probe(*args):
            run(*client, *args, stdin=(TESTS / "p2-http.py").read_text(encoding="utf-8"), env=env)

        try:
            run(*compose, "up", "-d", "backend", "mysql-slave1", "mysql-slave2", "memcached", "neo4j", "rabbitmq")
            probe("ready", "backend")
            if sql("SELECT COUNT(*) FROM flyway_schema_history WHERE version='8' AND success=1;") != "1":
                raise RuntimeError("V8 migration missing")
            sql("UPDATE sys_config SET config_value='false' WHERE config_key='sys.account.captchaOnOff';")
            redis("del", "sys_config:sys.account.captchaOnOff")
            run(*compose, "up", "-d", "--no-deps", "backend2", "backend3")
            probe("ready", *NODES)
            run(*compose, "up", "-d", "--no-deps", "frontend")
            probe("smoke")
            plans = sql((TESTS / "p2-query-plans.sql").read_text(encoding="utf-8"))
            print(plans.replace("\\n", "\n"), flush=True)
            for index in ("idx_mes_order_created", "idx_mes_notice_parent_code", "idx_mes_txn_date"):
                if "using " + index not in plans:
                    raise RuntimeError("Expected index in execution plan: " + index)
            try:
                sql("STOP REPLICA SQL_THREAD;", "mysql-slave1")
                probe("paused")
            finally:
                sql("START REPLICA SQL_THREAD;", "mysql-slave1")
            probe("restored")
            # More than two batches and one unrelated key; no database-wide FLUSH or KEYS.
            redis("eval", "for i=1,605 do redis.call('set','mes:cache:dv_machinery_list:p2-'..i,'1') end "
                  "return redis.call('set','mes:cache:dv_machinery_list_other:p2','guard')", "0")
            run(*client, "--test-db", stdin=(ROOT / "scripts/cache-cross-instance.py").read_text(encoding="utf-8"), env=env)
            if redis("--scan", "--pattern", "mes:cache:dv_machinery_list:p2-*") or redis(
                    "get", "mes:cache:dv_machinery_list_other:p2") != "guard":
                raise RuntimeError("Redis cache namespace mismatch")
            stats = redis("info", "commandstats")
            if "cmdstat_unlink:" not in stats or "cmdstat_keys:" in stats:
                raise RuntimeError("Expected Redis UNLINK without KEYS")
            print("PASS 605 Redis keys cleared, adjacent prefix retained, no KEYS", flush=True)
            for script in ("graph-p1.py", "graph-reconcile-p2.py"):
                run(sys.executable, "-B", TESTS / script, "--lab", path, env=env)
            probe("scheduled")
            print("PASS P2 regression", flush=True)
        finally:
            run(*compose, "down", "--volumes", "--timeout", "8")


if __name__ == "__main__":
    main()
