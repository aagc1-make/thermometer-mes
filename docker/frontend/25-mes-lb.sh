#!/bin/sh
set -eu

algorithm=${MES_LB_ALGORITHM:-round_robin}
case "$algorithm" in
    round_robin) directive='# default round robin' ;;
    least_conn)  directive='least_conn;' ;;
    ip_hash)     directive='ip_hash;' ;;
    *)
        echo 'MES_LB_ALGORITHM must be round_robin, least_conn or ip_hash' >&2
        exit 1
        ;;
esac
printf '%s\n' "$directive" > /etc/nginx/mes-lb.inc
echo "MES upstream algorithm: $algorithm"
