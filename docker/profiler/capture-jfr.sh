#!/usr/bin/env bash
set -euo pipefail

DURATION="${1:-30}"
PREFIX="${2:-mes-profile}"
OUT_DIR="${JFR_OUT_DIR:-/app/jfr}"
STAMP="$(date +%Y%m%d-%H%M%S)"
BASE="${OUT_DIR}/${PREFIX}-${STAMP}"
JFR_FILE="${BASE}.jfr"

mkdir -p "${OUT_DIR}"

# 查找共享 PID 命名空间中的后端 JVM 进程
TARGET_PID="$(jcmd | awk '/app\.jar/ {print $1; exit}')"
if [ -z "${TARGET_PID}" ]; then
  TARGET_PID="$(jcmd | awk '!/JCmd/ && /^[0-9]+/ {print $1; exit}')"
fi

if [ -z "${TARGET_PID}" ]; then
  echo "[profiler] 未找到可 attach 的 JVM 进程，请确认 backend 容器正在运行且共享 pid/tmp。" >&2
  exit 1
fi

echo "[profiler] 目标 JVM PID=${TARGET_PID}，开始采集 JFR（时长 ${DURATION}s，输出 ${JFR_FILE}）..."
jcmd "${TARGET_PID}" JFR.start name="mes-jfr-${STAMP}" settings=profile duration="${DURATION}s" filename="${JFR_FILE}"

# 等待录制完成（多留 3 秒给 JVM 刷盘）
sleep "$((DURATION + 3))"

if [ ! -s "${JFR_FILE}" ]; then
  echo "[profiler] 等待刷盘中，尝试主动 JFR.dump..."
  jcmd "${TARGET_PID}" JFR.dump name="mes-jfr-${STAMP}" filename="${JFR_FILE}" || true
fi

if [ ! -s "${JFR_FILE}" ]; then
  echo "[profiler] JFR 文件未生成或为空：${JFR_FILE}" >&2
  exit 1
fi

echo "[profiler] JFR 采集完成（$(wc -c < "${JFR_FILE}") bytes），正在生成火焰图与热点报告..."
java -cp /opt/profiler JfrFlameGraphGenerator "${JFR_FILE}" "${BASE}"

echo "[profiler] 产物已输出："
echo "  - ${JFR_FILE}"
echo "  - ${BASE}.folded"
echo "  - ${BASE}-flamegraph.html"
echo "  - ${BASE}-hotspots.md"
