#!/bin/bash
# 从库初始化：等待主库与复制账号就绪后建立 GTID 半同步复制（DB-01 一主两从）
set -e

MASTER_HOST="${MYSQL_MASTER_HOST:-mysql-master}"
MASTER_ROOT_PASSWORD="${MYSQL_MASTER_ROOT_PASSWORD:-${MYSQL_ROOT_PASSWORD}}"

echo "[slave-init] waiting for ${MASTER_HOST} ..."
for _ in $(seq 1 90); do
  if mysqladmin ping -h"${MASTER_HOST}" -uroot -p"${MASTER_ROOT_PASSWORD}" --silent >/dev/null 2>&1; then
    break
  fi
  sleep 2
done

echo "[slave-init] waiting for replication user ..."
for _ in $(seq 1 60); do
  if mysql -h"${MASTER_HOST}" -u"${MYSQL_REPLICATION_USER}" -p"${MYSQL_REPLICATION_PASSWORD}" -e "SELECT 1" >/dev/null 2>&1; then
    break
  fi
  sleep 2
done

mysql -uroot -p"${MYSQL_ROOT_PASSWORD}" <<-EOSQL
CHANGE REPLICATION SOURCE TO
  SOURCE_HOST='${MASTER_HOST}',
  SOURCE_PORT=3306,
  SOURCE_USER='${MYSQL_REPLICATION_USER}',
  SOURCE_PASSWORD='${MYSQL_REPLICATION_PASSWORD}',
  SOURCE_AUTO_POSITION=1,
  GET_SOURCE_PUBLIC_KEY=1;
START REPLICA;
EOSQL

echo "[slave-init] replica started, source=${MASTER_HOST}"
