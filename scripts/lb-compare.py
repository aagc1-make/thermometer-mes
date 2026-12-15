"""Run from project root: python3 scripts/lb-compare.py (requires Docker)."""
from contextlib import ExitStack
from datetime import datetime
from pathlib import Path
import json
import subprocess
import uuid

ROOT = Path(__file__).resolve().parents[1]
NGINX = "nginx:1.27-alpine"
PYTHON = "python:3.10"
PROBE = ["-v", f"{ROOT}/docker/lb/probe.py:/probe.py:ro", PYTHON, "python", "/probe.py"]
FRONTEND = ["-v", f"{ROOT}/docker/frontend/nginx.conf:/etc/nginx/conf.d/default.conf:ro",
            "-v", f"{ROOT}/docker/frontend/25-mes-lb.sh:/docker-entrypoint.d/25-mes-lb.sh:ro"]


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True).strip()


def launch(stack, network, *args):
    container = docker("run", "-d", "--network", network, *args)
    stack.callback(docker, "rm", "-f", container)
    return container


def run():
    result = subprocess.run(["docker", "run", "--rm", "--network", "none", *FRONTEND,
                             "-e", "MES_LB_ALGORITHM=invalid", NGINX, "nginx", "-t"],
                            text=True, capture_output=True)
    if result.returncode == 0 or "MES_LB_ALGORITHM must be" not in result.stderr:
        raise RuntimeError("Invalid algorithm check failed: " + result.stderr)
    rows = []
    with ExitStack() as resources:
        network = docker("network", "create", "--internal", "mes-lb-" + uuid.uuid4().hex)
        resources.callback(docker, "network", "rm", network)
        for name in ("backend", "backend2", "backend3"):
            launch(resources, network, "--network-alias", name, *PROBE, name)
        for mode in ("round_robin", "least_conn", "ip_hash"):
            with ExitStack() as test:
                proxy = launch(test, network, *FRONTEND, "-e", "MES_LB_ALGORITHM=" + mode, NGINX)
                data = json.loads(docker("run", "--rm", "--network", "container:" + proxy,
                                         *PROBE, "client"))
                config = docker("exec", proxy, "nginx", "-T")
                for directive in ("least_conn", "ip_hash"):
                    if (directive + ";" in config) != (directive == mode):
                        raise RuntimeError(f"Wrong generated directive for {mode}")
                a, b, c = (data["counts"].get(name, 0) for name in ("backend", "backend2", "backend3"))
                if (a + b + c != 240 or min(a, b, c) == 0 or
                        (mode == "round_robin" and max(a, b, c) - min(a, b, c) > 1) or
                        (mode == "least_conn" and c >= min(a, b)) or
                        (mode == "ip_hash" and data["sticky"] != 12)):
                    raise RuntimeError(f"{mode} distribution failed: {data}")
                rows.append(f"| {mode} | {a} | {b} | {c} | {data['sticky']}/12 | "
                            f"{data['rps']:.2f} | {data['p95']:.2f} |")
    return rows


if __name__ == "__main__":
    rows = run()
    report = f"""# Nginx 三种负载均衡算法实测

测试时间为 {datetime.now().astimezone().isoformat(timespec='seconds')}。在项目根目录执行 `python3 scripts/lb-compare.py` 可重新生成本报告。

独立 Docker 内部网络使用 `{NGINX}`、项目的前端配置与启动脚本，以及三个 `{PYTHON}` 模拟后端。模拟请求处理时间分别为 10、10、80 ms。未连接 MES 或数据库，吞吐量只适用于本实验。没有发布主机端口。

每种算法用 12 个不同 /24 的真实回环源地址并发发起请求，每个源地址串行请求 20 次。预热请求不计入结果。每次请求均校验 HTTP 200、后端标识和 X-Upstream，失败或重试即终止。P95 包含连接和响应读取时间。

| 算法 | 后端 1 | 后端 2 | 后端 3（慢） | 仅命中一个后端的源地址 | 请求/秒 | P95（ms） |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
""" + "\n".join(rows) + """

三个模式均通过配置与分布校验。轮询均匀分发，最少连接减少了慢节点的请求量，IP 哈希将各来源固定到单一节点。非法算法启动被拒绝。
"""
    (ROOT / "perf/lb-comparison.md").write_text(report, encoding="utf-8")
    print(report)
