"""Run only against an isolated MES test database; see perf/cache-p1.md."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
import os
import sys
from time import monotonic, sleep
from urllib.request import Request, urlopen
from uuid import uuid4

DEVICE = "/mes/dv/machinery"
NODES = ("http://backend:8080", "http://backend2:8080", "http://backend3:8080")
LIMIT = 1.0


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


class CacheTest:
    def __init__(self, nodes):
        self.nodes = nodes
        self.code = "CACHE-P1-" + uuid4().hex[:12]
        self.query = DEVICE + "/list?machineryCode=" + self.code + "&pageNum=1&pageSize=10"
        self.token = os.getenv("MES_REGRESSION_TOKEN")
        self.id = None
        self.samples = []

    def call(self, node, path, method="GET", body=None):
        headers = {"Content-Type": "application/json"}
        if self.token:
            headers["Authorization"] = "Bearer " + self.token
        req = Request(self.nodes[node] + path, method=method, headers=headers,
                      data=json.dumps(body).encode() if body is not None else None)
        with urlopen(req, timeout=8) as response:
            data = json.load(response)
        require(data["code"] == 200, f"{node + 1} {method} {path} 业务码 {data['code']}")
        return data

    def stats(self):
        counters = []
        for node in range(3):
            stats = self.call(node, "/mes/optimization/cache/stats")["data"]
            provider = ("redis", "redis", "memcached")[node]
            require(stats["enabled"] and stats["provider"].lower() == provider and
                    stats["l2"][provider] == "UP", f"实例 {node+1} 缓存未启用或 {provider} 不可用")
            values = stats["caches"].get("dv_machinery_list", {})
            # The application serializes Java Long values as strings.
            counters.append({key: int(values.get(key, 0)) for key in ("l1Hits", "redisHits", "memcachedHits")})
        return counters

    def read(self, node, query=None):
        result = self.call(node, query or self.query)
        rows = result["rows"]
        require(int(result["total"]) == len(rows) <= 1, "设备结果数量异常")
        if not rows:
            return None
        row = rows[0]
        require(row["machineryCode"] == self.code and (self.id is None or self.id == row["machineryId"]),
                "读取到了不同设备")
        return row

    def preheat(self):
        before = self.stats()
        # Different request keys force independent L2 fills. C writes to Memcached first.
        for query, order in ((self.query, (0, 1, 2)), (self.query + "&status=STOP", (2, 0, 1))):
            for node in order:
                require(self.read(node, query) is None, "随机设备编码已存在")
                if node == 2:
                    sleep(0.05)  # spymemcached.set is asynchronous.
        for node in range(3):
            old = self.stats()
            require(self.read(node) is None, "设备初始应为空")
            new = self.stats()
            for index in range(3):
                hits = new[index]["l1Hits"] - old[index]["l1Hits"]
                require(hits == int(index == node), "L1 命中不独立，请直连三个不同实例并暂停其他设备列表访问")
        for layer in ("redisHits", "memcachedHits"):
            require(sum(end[layer] - start[layer] for start, end in zip(before, new)) > 0,
                    f"未观测到 {layer} 增长")

    def verify(self, writer, action, expected):
        start = monotonic()

        def observe(reader):
            stale = 0
            while True:
                row = self.read(reader)
                elapsed = monotonic() - start
                require(elapsed <= LIMIT, f"{action} 实例 {reader+1} 超过 1 秒未确认新值")
                if (row["machineryName"] if row else None) == expected:
                    break
                stale += 1
                sleep(0.025)
            # Check again after the configured 500 ms delayed invalidation.
            sleep(max(0.0, start + 0.65 - monotonic()))
            again = self.read(reader)
            require((again["machineryName"] if again else None) == expected,
                    f"{action} 实例 {reader+1} 二次读取回退")
            return elapsed * 1000, stale, row["machineryId"] if row else None

        with ThreadPoolExecutor(max_workers=3) as pool:
            results = list(pool.map(observe, range(3)))
        require(len({r[2] for r in results}) == 1, "三实例设备 ID 不一致")
        self.samples.append((writer, action, results))
        return results[0][2]

    def run(self):
        if not self.token:
            self.token = self.call(0, "/login", "POST", dict(username=os.getenv("MES_TEST_USER", "admin"),
                                                            password=os.environ["MES_TEST_PASSWORD"]))["token"]
        self.preheat()
        payload = dict(machineryCode=self.code, machineryName=self.code, machineryTypeId=9901,
                       workshopId=9501, status="STOP")
        try:
            self.call(0, DEVICE, "POST", payload)
            self.id = self.verify(0, "新增", self.code)
            for writer in range(3):
                name = self.code + "-" + str(writer+1)
                self.call(writer, DEVICE, "PUT", dict(machineryId=self.id, machineryCode=self.code,
                                                     machineryName=name))
                self.verify(writer, "改名", name)
            self.call(2, f"{DEVICE}/{self.id}", "DELETE")
            self.verify(2, "删除", None)
            self.stats()
        finally:
            # An interrupted POST may already have committed. Only touch this run's random code.
            for node in range(3):
                try:
                    row = self.read(node, self.query + "&cleanup=" + uuid4().hex)
                    if row:
                        self.call(node, DEVICE + "/" + str(row["machineryId"]), "DELETE")
                    break
                except Exception:
                    if node == 2:
                        raise

    def report(self):
        print("# P1 三实例缓存一致性测试\n")
        print(f"执行时间 {datetime.now(timezone.utc).isoformat(timespec='seconds')}。临时设备 {self.code} 已删除。\n")
        print("实例 1、2 使用 Redis，实例 3 使用 Memcached。已核对各自独立的 Caffeine 命中增量，"
              "以及 Redis 和 Memcached 两类命中增量。\n")
        print("| 写实例 | 操作 | 实例 1 毫秒 | 实例 2 毫秒 | 实例 3 毫秒 | 旧值次数 |")
        print("|---|---|---:|---:|---:|---:|")
        for writer, action, results in self.samples:
            times = " | ".join(f"{r[0]:.2f}" for r in results)
            print(f"| {writer+1} | {action} | {times} | {sum(r[1] for r in results)} |")
        print("\n每轮从写响应返回开始计时，三个实例并发读取同一设备列表，旧值每 25 毫秒重试。"
              "15 组均在 1 秒内确认预期值，写后至少 650 毫秒复读均一致。"
              "耗时包含网络和请求处理时间，采样不代表任意时刻均无旧值。\n")
        print("## 复测\n\n仅在专用测试库执行。需有基础设备类型 9901、车间 9501、设备增删改查权限，"
              "暂停其他设备列表流量。通过环境变量 MES_REGRESSION_TOKEN 传入登录令牌，"
              "免验证码测试库也可使用 MES_TEST_USER 和 MES_TEST_PASSWORD。"
              "脚本会创建并删除临时设备，审计日志等业务副作用可能保留。\n")
        print('```sh\ndocker run --rm -i --network ktg-mes_default -e MES_REGRESSION_TOKEN '
              'python:3.10 python - --test-db < scripts/cache-cross-instance.py\n```')


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--test-db", required=True, action="store_true", help="确认仅对隔离测试库执行写操作")
    parser.add_argument("--nodes", nargs=3, default=NODES, help="三个后端直连地址，依次为 Redis、Redis、Memcached")
    args = parser.parse_args()
    test = CacheTest([url.rstrip("/") for url in args.nodes])
    print("本次测试设备", test.code, file=sys.stderr)
    test.run()
    test.report()
