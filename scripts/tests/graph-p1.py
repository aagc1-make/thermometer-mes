"""Run only against a disposable Compose stack with backend, mysql-master and Neo4j."""
import argparse
import json
import secrets
import subprocess
import time
from datetime import date


def run(args, stdin=None):
    return subprocess.check_output(args, text=True, input=stdin).strip()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--lab", required=True, help="Isolated Compose file (project name must end in -lab)")
    args = parser.parse_args()
    compose = ["docker", "compose", "-f", args.lab]
    config = json.loads(run(compose + ["config", "--format", "json"]))
    name = config["name"]
    if not name.endswith("-lab") or not config["networks"]["default"].get("internal"):
        raise RuntimeError("Only an isolated internal network with a -lab project is supported")

    def sql(statement):
        return run(compose + ["exec", "-T", "mysql-master", "sh", "-c",
                              'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -N -B -uroot "$MYSQL_DATABASE"'],
                   statement)

    suffix = date.today().strftime("%Y%m%d") + f"{secrets.randbelow(100000):05d}"
    a, b, q, s, new_s, item, wo, batch = codes = [prefix + suffix for prefix in
                                                  ("pa", "pb", "pq", "ps", "pr", "pi", "pw", "pc")]
    keys = ",".join(f"'{code}'" for code in codes)
    fixtures = [("wm_sales_notice", "notice_code"), ("qc_oqc", "oqc_code"),
                ("wm_batch", "batch_code"), ("pro_workorder", "workorder_code"),
                ("wm_sales_order", "order_code"), ("md_item", "item_code")]
    # The credential travels on stdin only and is never emitted in the report or command line.
    client = """
import base64, json, sys, urllib.request
auth, codes = json.load(sys.stdin)
query = '''MATCH (n) WHERE n.code IN $codes AND any(label IN labels(n) WHERE label STARTS WITH 'Mes')
OPTIONAL MATCH (n)-[r]->(m)
RETURN n.code, n.name, n.status, n.result, type(r), m.code'''
request = urllib.request.Request("http://neo4j:7474/db/neo4j/query/v2",
    json.dumps({"statement":query, "parameters":{"codes":codes}}).encode(),
    {"Content-Type":"application/json", "Authorization":"Basic "+base64.b64encode(auth.encode()).decode()})
print(json.dumps(json.load(urllib.request.urlopen(request, timeout=10))["data"]["values"]))
"""

    def graph():
        return json.loads(run(["docker", "run", "--rm", "-i", "--network",
                               config["networks"]["default"]["name"], "python:3.10", "python", "-c", client],
                              json.dumps([config["services"]["neo4j"]["environment"]["NEO4J_AUTH"]
                                          .replace("/", ":", 1), codes])))

    def wait(stage, expected_nodes, expected_edges, expected_attrs=None):
        start = time.monotonic()
        while True:
            rows = graph()
            attrs = {row[0]: row[1:4] for row in rows}
            edges = sorted((row[0], row[4], row[5]) for row in rows if row[4])
            if (set(attrs) == expected_nodes and edges == sorted(expected_edges)
                    and all(attrs[k][idx] == v for k, idx, v in (expected_attrs or []))):
                print(f"PASS {stage}: {len(attrs)} nodes, {len(edges)} edges, {time.monotonic()-start:.2f}s",
                      flush=True)
                return
            if time.monotonic() - start > 30:
                print(sql(f"SELECT event_type, biz_code, status, detail FROM mes_graph_sync_event "
                          f"WHERE biz_code IN ({keys}) ORDER BY id DESC LIMIT 20"))
                raise RuntimeError(f"{stage} failed: {rows}")
            time.sleep(0.35)

    if sql("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() "
           "AND trigger_name LIKE 'trg_graph_%'") != "18":
        raise RuntimeError("V7 migration missing")
    for table, column in fixtures + [("mes_graph_sync_event", "biz_code")]:
        if sql(f"SELECT COUNT(*) FROM {table} WHERE {column} IN ({keys})") != "0":
            raise RuntimeError("Fixture key already in use")
    if graph():
        raise RuntimeError("Fixture code already present in graph")

    order = f"INSERT INTO wm_sales_order(order_code,order_name,client_id) VALUES ('{a}','P1',1)"
    sql(f"START TRANSACTION; {order}; ROLLBACK;")
    if sql(f"SELECT COUNT(*) FROM mes_graph_sync_event WHERE biz_code='{a}'") != "0":
        raise RuntimeError("Rolled back business write leaked an event")
    print("PASS transaction rollback", flush=True)
    try:
        sql(f"""START TRANSACTION;
        INSERT INTO wm_sales_notice(notice_code,notice_name,so_code) VALUES ('{s}','P1','{a}');
        INSERT INTO qc_oqc(oqc_code,template_id,source_doc_type,source_doc_code,client_id,client_code,client_name,
            item_id,item_code,quantity_out,quantity_check,check_result)
            VALUES ('{q}',1,'SALES_ORDER','{a}',1,'P1','P1',1,'{item}',1,1,'PASS');
        INSERT INTO wm_batch(batch_code,item_id,item_code,workorder_code) VALUES ('{batch}',1,'{item}','{wo}');
        INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,source_code,product_id,
            product_code,product_name,unit_of_measure,request_date,ancestors)
            VALUES ('{wo}','P1','ORDER','{a}',1,'{item}','P1','ea',NOW(),'0');
        INSERT INTO md_item(item_code,item_name,unit_of_measure,item_or_product) VALUES ('{item}','P1','ea','ITEM');
        {order}, ('{b}','P1',1);
        COMMIT;""")
        shared = {(wo, "PRODUCES_ITEM", item), (wo, "PRODUCES_BATCH", batch),
                  (batch, "OF_ITEM", item), (q, "INSPECTS_ITEM", item)}
        wait("insert, child before parent", set(codes) - {new_s}, shared | {
            (a, "HAS_SHIPMENT", s), (a, "HAS_OQC", q), (a, "GENERATES_WORKORDER", wo)})
        sql(f"""START TRANSACTION;
        UPDATE wm_sales_notice SET so_code='{b}',notice_code='{new_s}',status='FINISHED' WHERE notice_code='{s}';
        UPDATE qc_oqc SET source_doc_code='{b}',check_result='FAIL' WHERE oqc_code='{q}';
        UPDATE pro_workorder SET source_code='{b}' WHERE workorder_code='{wo}';
        UPDATE md_item SET item_name='P1 revised' WHERE item_code='{item}';
        COMMIT;""")
        wait("rename, update, replace relationships", set(codes) - {s}, shared | {
            (b, "HAS_SHIPMENT", new_s), (b, "HAS_OQC", q), (b, "GENERATES_WORKORDER", wo)},
             [(new_s, 1, "FINISHED"), (q, 2, "FAIL"), (item, 0, "P1 revised")])
        sql(f"DELETE FROM qc_oqc WHERE oqc_code='{q}'; DELETE FROM wm_sales_notice WHERE notice_code='{new_s}';")
        wait("remove inspection and shipment, preserve shared item", {a, b, item, wo, batch},
             (shared - {(q, "INSPECTS_ITEM", item)}) | {(b, "GENERATES_WORKORDER", wo)})
    finally:
        sql("START TRANSACTION; " + " ".join(f"DELETE FROM {t} WHERE {k} IN ({keys});"
                                               for t, k in fixtures) + " COMMIT;")
        wait("cleanup", set(), set())
        summary = sql(f"SELECT status, COUNT(*) FROM mes_graph_sync_event WHERE biz_code IN ({keys}) GROUP BY status")
        print("events:", summary)
        if not summary.startswith("DONE\t") or "\n" in summary:
            raise RuntimeError("Unexpected event status")
        sql(f"DELETE FROM mes_graph_sync_event WHERE biz_code IN ({keys}) AND status='DONE'")


if __name__ == "__main__":
    main()
