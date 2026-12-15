"""Prepare a fresh MES checkout or check it without starting or changing services."""
import argparse
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
RESOURCES = ROOT / "backend/ktg-mes/ktg-admin/src/main/resources"
ENV = ROOT / ".env"
DRUID = RESOURCES / "application-druid.yml"
PASSWORDS = {"MYSQL_ROOT_PASSWORD", "MYSQL_REPLICATION_PASSWORD", "RABBITMQ_PASSWORD",
             "MINIO_SECRET_KEY", "NEO4J_PASSWORD"}


def docker(*args):
    result = subprocess.run(["docker", *args], cwd=ROOT, capture_output=True, text=True)
    if result.returncode:
        # Compose diagnostics can include expanded environment variables.
        raise ValueError("docker " + " ".join(args[:2]) + " 失败，请检查 Docker 服务、权限和 .env 配置")
    return result.stdout


def create(path, content):
    if not path.exists():
        with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w",
                       encoding="utf-8") as file:
            file.write(content)
        print("已创建", path.relative_to(ROOT))


def initialize():
    if not ENV.exists():
        project = json.loads(docker("compose", "--env-file", ".env.example",
                                    "config", "--format", "json"))["name"]
        volumes = docker("volume", "ls", "--filter", "label=com.docker.compose.project=" + project,
                         "--format", "{{.Name}}")
        if volumes.strip():
            raise ValueError(f"已有 {project} 数据卷，请恢复原 .env，避免生成不匹配的数据库密码")
        lines = (ROOT / ".env.example").read_text(encoding="utf-8").splitlines()
        for index, line in enumerate(lines):
            key = line.partition("=")[0]
            if key in PASSWORDS:
                lines[index] = key + "=" + secrets.token_hex(16)
        create(ENV, "\n".join(lines) + "\n")
    create(DRUID, (RESOURCES / "application-druid.example.yml").read_text(encoding="utf-8"))


def check(services, running):
    errors = []
    env = services["frontend"]["environment"]
    if env["MES_LB_ALGORITHM"] not in {"round_robin", "least_conn", "ip_hash"}:
        errors.append("MES_LB_ALGORITHM 仅支持 round_robin、least_conn、ip_hash")
    mysql = services["mysql-master"]["environment"]
    for key in ("MYSQL_ROOT_PASSWORD", "MYSQL_REPLICATION_PASSWORD"):
        if not mysql.get(key) or mysql[key].startswith("change_me_"):
            errors.append("请设置 " + key + "，不要使用示例密码")
    ports = {}
    for name, service in services.items():
        for mapping in service.get("ports", []):
            port = int(mapping["published"])
            if not 1 <= port <= 65535:
                errors.append(f"{name} 端口 {port} 无效")
            elif port in ports:
                errors.append(f"{name} 和 {ports[port]} 端口 {port} 重复")
            elif (name, port) not in running:
                with socket.socket() as sock:
                    try:
                        sock.bind(("0.0.0.0", port))
                    except OSError as exc:
                        errors.append(f"{name} 端口 {port} 不可用 ({exc})")
            ports[port] = name
    if errors:
        raise ValueError("\n".join(errors))


def main():
    parser = argparse.ArgumentParser(description="MES Compose 启动前检查，不启动容器")
    parser.add_argument("--init", action="store_true", help="补齐缺失的本地配置，不覆盖已有文件")
    args = parser.parse_args()
    if args.init:
        initialize()
    if not ENV.is_file():
        raise ValueError("缺少 .env，首次安装请使用 --init")
    for script in ("master-init.sh", "slave-init.sh"):
        path = ROOT / "docker/mysql" / script
        if not path.is_file() or not os.access(path, os.X_OK) or b"\r\n" in path.read_bytes():
            raise ValueError(f"{path.name} 需要存在、可执行且使用 LF 换行，检查 docker/mysql 目录")
    if not DRUID.is_file():
        print("本地 Maven 运行需使用 --init 补齐 application-druid.yml，容器构建使用模板")
    services = json.loads(docker("compose", "config", "--format", "json"))["services"]
    rows = docker("compose", "ps", "--format", "json").strip()
    containers = json.loads(rows) if rows.startswith("[") else [json.loads(row) for row in rows.splitlines()]
    running = {(item["Service"], port["PublishedPort"]) for item in containers
               for port in item.get("Publishers") or [] if port.get("PublishedPort")}
    check(services, running)
    print("Compose 配置、负载均衡算法和宿主端口检查通过。启动命令为 docker compose up -d --build")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError) as error:
        sys.exit(f"检查失败，{error}")
