#!/bin/bash
# 主库初始化：创建复制账号 + 开启半同步复制（DB-01 一主两从）
set -e

mysql -uroot -p"${MYSQL_ROOT_PASSWORD}" <<-EOSQL
CREATE USER IF NOT EXISTS '${MYSQL_REPLICATION_USER}'@'%'
  IDENTIFIED WITH mysql_native_password BY '${MYSQL_REPLICATION_PASSWORD}';
GRANT REPLICATION SLAVE ON *.* TO '${MYSQL_REPLICATION_USER}'@'%';
FLUSH PRIVILEGES;

-- 半同步复制：等至少一个从库 ACK 才返回提交成功，超时 1s 自动降级为异步
INSTALL PLUGIN rpl_semi_sync_master SONAME 'semisync_master.so';
SET PERSIST rpl_semi_sync_master_enabled=ON;
SET PERSIST rpl_semi_sync_master_timeout=1000;
EOSQL

echo "[master-init] replication user '${MYSQL_REPLICATION_USER}' created, semi-sync enabled"
