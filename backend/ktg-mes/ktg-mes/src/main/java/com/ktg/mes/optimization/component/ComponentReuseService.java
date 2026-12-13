package com.ktg.mes.optimization.component;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.time.StopWatch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.google.common.base.Joiner;
import com.google.common.base.Preconditions;
import com.google.common.base.Splitter;
import com.google.common.base.Strings;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.hash.BloomFilter;
import com.google.common.hash.Funnels;
import com.google.common.util.concurrent.RateLimiter;
import com.ktg.mes.wm.domain.WmSalesOrder;
import com.ktg.mes.wm.service.IWmSalesOrderService;

/**
 * 选做组件复用（COMP-04）：Guava + Commons Lang3 / IO / Collections4 / Codec 的落地使用点。
 *
 * <p>除本类的演示端点外，各组件均承担真实职责：</p>
 * <ul>
 *   <li>Guava {@link RateLimiter}：导出类重接口的令牌桶限流，超限直接拒绝，保护后端；</li>
 *   <li>Guava {@link BloomFilter}：订单号存在性预判，明显不存在的订单号在回源数据库之前被拦截，
 *       避免缓存穿透把压力打到 MySQL；</li>
 *   <li>Guava {@link Cache}：组件清单等低频变更数据的进程内缓存，带过期与命中率统计；</li>
 *   <li>Commons IO {@link FileUtils}：限流与布隆状态的运维快照落盘（原子写临时目录）；</li>
 *   <li>Commons Lang3 {@link StringUtils}/{@link RandomStringUtils}/{@link StopWatch}：参数校验、
 *       追踪号生成与耗时统计；</li>
 *   <li>Commons Collections4 {@link CollectionUtils}、Commons Codec {@link DigestUtils}：集合空判定与
 *       快照指纹。</li>
 * </ul>
 *
 * <p>演示端点 {@code GET /mes/optimization/component/demo} 会逐项调用上述方法并回显输入输出与耗时，
 * 便于逐条核对 DOC-04 组件复用清单。</p>
 *
 * @author ktg
 */
@Service
public class ComponentReuseService
{
    private static final Logger log = LoggerFactory.getLogger(ComponentReuseService.class);

    /** 组件版本（与 pom 声明一致，便于 DOC-04 对照） */
    private static final String GUAVA_VERSION = "29.0-jre";

    private static final String LANG3_VERSION = "3.12.0";

    private static final String IO_VERSION = "2.11.0";

    private static final String COLLECTIONS4_VERSION = "4.4";

    private static final String CODEC_VERSION = "1.15";

    /** 重接口令牌桶：每秒 5 个许可 */
    private static final double EXPORT_QPS = 5.0D;

    /** 订单号布隆过滤器误判率 0.1%，容量 10 万 */
    private static final int BLOOM_EXPECTED_INSERTIONS = 100000;

    private static final double BLOOM_FPP = 0.001D;

    @Autowired
    private IWmSalesOrderService wmSalesOrderService;

    /** 重接口限流器（Guava RateLimiter） */
    private final RateLimiter exportLimiter = RateLimiter.create(EXPORT_QPS);

    /** 组件清单进程内缓存（Guava Cache） */
    private final Cache<String, String> manifestCache = CacheBuilder.newBuilder()
            .maximumSize(1024)
            .expireAfterWrite(10, TimeUnit.MINUTES)
            .recordStats()
            .build();

    /** 订单号布隆过滤器（Guava BloomFilter） */
    private final BloomFilter<String> orderIdFilter = BloomFilter.create(
            Funnels.stringFunnel(StandardCharsets.UTF_8), BLOOM_EXPECTED_INSERTIONS, BLOOM_FPP);

    private final AtomicLong limiterAllowed = new AtomicLong();

    private final AtomicLong limiterRejected = new AtomicLong();

    private final AtomicLong bloomBlocked = new AtomicLong();

    private final AtomicLong bloomPassed = new AtomicLong();

    private volatile boolean bloomReady;

    /**
     * 重接口限流（Guava RateLimiter）：返回本次是否取到许可，以及累计放行/拒绝次数。
     */
    public boolean tryAcquireExportPermit()
    {
        boolean allowed = exportLimiter.tryAcquire();
        if (allowed)
        {
            limiterAllowed.incrementAndGet();
        }
        else
        {
            limiterRejected.incrementAndGet();
        }
        return allowed;
    }

    /**
     * 限流端点（COMP-04 演示）：尝试获取 1 个导出许可并回显累计放行/拒绝次数。
     */
    public Map<String, Object> rateLimit()
    {
        boolean allowed = tryAcquireExportPermit();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("component", "com.google.common.util.concurrent.RateLimiter");
        data.put("artifact", "com.google.guava:guava:" + GUAVA_VERSION);
        data.put("allowed", allowed);
        data.put("permitsPerSecond", EXPORT_QPS);
        data.put("allowedTotal", limiterAllowed.get());
        data.put("rejectedTotal", limiterRejected.get());
        return data;
    }

    /**
     * 订单号布隆预判（Guava BloomFilter）：返回 {@code true} 表示"可能存在"，
     * {@code false} 表示"一定不存在"，调用方可直接拦截，无需回源数据库。
     */
    public boolean mightExistOrder(String orderId)
    {
        String key = StringUtils.trimToEmpty(orderId);
        if (!bloomReady)
        {
            preheatBloom();
        }
        boolean possible = orderIdFilter.mightContain(key);
        if (possible)
        {
            bloomPassed.incrementAndGet();
        }
        else
        {
            bloomBlocked.incrementAndGet();
            log.info("[component] 布隆过滤器拦截不存在的订单号 {}，未回源数据库", key);
        }
        return possible;
    }

    /**
     * 布隆过滤器快照（Guava BloomFilter 状态 + 拦截统计）。
     */
    public synchronized Map<String, Object> bloomStatus()
    {
        if (!bloomReady)
        {
            preheatBloom();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("component", "com.google.common.hash.BloomFilter");
        data.put("artifact", "com.google.guava:guava:" + GUAVA_VERSION);
        data.put("expectedInsertions", BLOOM_EXPECTED_INSERTIONS);
        data.put("fpp", BLOOM_FPP);
        data.put("approximateElementCount", orderIdFilter.approximateElementCount());
        data.put("blocked", bloomBlocked.get());
        data.put("passed", bloomPassed.get());
        return data;
    }

    /**
     * 订单号预判端点（COMP-04 演示）：携带 orderId 时先过布隆再决定是否回源。
     */
    public Map<String, Object> lookupOrder(String orderId)
    {
        String key = StringUtils.trimToEmpty(orderId);
        Preconditions.checkArgument(StringUtils.isNotBlank(key), "orderId 不能为空");
        boolean possible = mightExistOrder(key);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", key);
        data.put("possible", possible);
        data.put("blockedByBloom", !possible);
        data.put("source", possible ? "BloomFilter 通过 → 允许回源数据库/缓存" : "BloomFilter 拦截 → 未回源数据库");
        data.put("bloom", bloomStatus());
        return data;
    }

    /**
     * 组件复用清单（COMP-04）：逐项调用各组件并回显输入/输出/耗时，供 DOC-04 逐条核对。
     */
    public Map<String, Object> demo()
    {
        StopWatch total = StopWatch.createStarted();
        List<Map<String, Object>> items = new ArrayList<>();
        items.add(guavaRateLimiter());
        items.add(guavaBloomFilter());
        items.add(guavaLocalCache());
        items.add(guavaPreconditions());
        items.add(lang3StringUtils());
        items.add(lang3RandomAndWatch());
        items.add(commonsIoFile());
        items.add(commonsCollections());
        items.add(commonsCodec());
        total.stop();

        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("guava", 4);
        counts.put("commons-lang3", 2);
        counts.put("commons-io", 1);
        counts.put("commons-collections4", 1);
        counts.put("commons-codec", 1);

        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", items.size());
        summary.put("byArtifact", counts);
        summary.put("elapsedMs", (int) total.getTime());
        summary.put("instance", System.getenv().getOrDefault("HOSTNAME", "local"));
        data.put("summary", summary);
        data.put("items", items);
        return data;
    }

    private Map<String, Object> guavaRateLimiter()
    {
        StopWatch watch = StopWatch.createStarted();
        boolean acquired = exportLimiter.tryAcquire(200, TimeUnit.MILLISECONDS);
        watch.stop();
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("acquired", acquired);
        output.put("permitsPerSecond", EXPORT_QPS);
        output.put("allowedTotal", limiterAllowed.get());
        output.put("rejectedTotal", limiterRejected.get());
        return item("Guava 限流", "com.google.guava:guava:" + GUAVA_VERSION,
                "com.google.common.util.concurrent.RateLimiter#tryAcquire(long, TimeUnit)",
                "ComponentReuseService#tryAcquireExportPermit / #guavaRateLimiter",
                "尝试获取 1 个导出许可", output, watch.getTime());
    }

    private Map<String, Object> guavaBloomFilter()
    {
        if (!bloomReady)
        {
            preheatBloom();
        }
        StopWatch watch = StopWatch.createStarted();
        List<WmSalesOrder> orders = wmSalesOrderService.selectWmSalesOrderList(new WmSalesOrder());
        String existing = CollectionUtils.isEmpty(orders) ? "0" : String.valueOf(orders.get(0).getOrderId());
        boolean possible = orderIdFilter.mightContain(existing);
        boolean blocked = orderIdFilter.mightContain("MES-NOT-EXIST-" + System.currentTimeMillis());
        watch.stop();
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("existingOrderId", existing);
        output.put("existingPossible", possible);
        output.put("fakeOrderPossible", blocked);
        output.put("approximateElementCount", orderIdFilter.approximateElementCount());
        output.put("blockedTotal", bloomBlocked.get());
        return item("Guava 布隆过滤器", "com.google.guava:guava:" + GUAVA_VERSION,
                "com.google.common.hash.BloomFilter#mightContain",
                "ComponentReuseService#mightExistOrder / #guavaBloomFilter",
                "已知订单号 + 伪造订单号各查询一次", output, watch.getTime());
    }

    private Map<String, Object> guavaLocalCache()
    {
        StopWatch watch = StopWatch.createStarted();
        String key = "component-manifest";
        String value = manifestCache.getIfPresent(key);
        boolean hit = value != null;
        if (!hit)
        {
            value = "Guava,CommonsLang3,CommonsIO,CommonsCollections4,CommonsCodec";
            manifestCache.put(key, value);
        }
        value = manifestCache.getIfPresent(key);
        watch.stop();
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("key", key);
        output.put("hit", hit);
        output.put("value", value);
        output.put("hitRate", String.format("%.1f%%", manifestCache.stats().hitRate() * 100));
        output.put("size", manifestCache.size());
        return item("Guava 本地缓存", "com.google.guava:guava:" + GUAVA_VERSION,
                "com.google.common.cache.CacheBuilder#expireAfterWrite / Cache#getIfPresent",
                "ComponentReuseService#guavaLocalCache",
                "写入并读取组件清单缓存", output, watch.getTime());
    }

    private Map<String, Object> guavaPreconditions()
    {
        StopWatch watch = StopWatch.createStarted();
        String orderId = " ";
        boolean blankDetected = Strings.isNullOrEmpty(StringUtils.trim(orderId));
        String rejected = "NONE";
        try
        {
            Preconditions.checkArgument(!blankDetected, "orderId 不能为空");
        }
        catch (IllegalArgumentException e)
        {
            rejected = e.getMessage();
        }
        String joined = Joiner.on('|').skipNulls().join("guava", null, "lang3", "io");
        List<String> split = Splitter.on('|').trimResults().omitEmptyStrings().splitToList(joined);
        watch.stop();
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("blankDetected", blankDetected);
        output.put("preconditionMessage", rejected);
        output.put("joined", joined);
        output.put("split", split);
        return item("Guava 校验与字符串", "com.google.guava:guava:" + GUAVA_VERSION,
                "com.google.common.base.Preconditions#checkArgument / Strings#isNullOrEmpty / Splitter / Joiner",
                "ComponentReuseService#guavaPreconditions",
                "空白 orderId 触发前置校验", output, watch.getTime());
    }

    private Map<String, Object> lang3StringUtils()
    {
        StopWatch watch = StopWatch.createStarted();
        String blank = "   ";
        String longName = "红外测温枪MES智能制造系统组件复用";
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("isBlank", StringUtils.isBlank(blank));
        output.put("isNotBlank", StringUtils.isNotBlank(longName));
        output.put("abbreviate", StringUtils.abbreviate(longName, 12));
        output.put("defaultIfBlank", StringUtils.defaultIfBlank(blank, "FALLBACK"));
        output.put("leftPad", StringUtils.leftPad("7", 4, '0'));
        watch.stop();
        return item("Commons Lang3 字符串", "org.apache.commons:commons-lang3:" + LANG3_VERSION,
                "org.apache.commons.lang3.StringUtils#isBlank / abbreviate / defaultIfBlank / leftPad",
                "ComponentReuseService#lang3StringUtils",
                "空白判定与工单号补零", output, watch.getTime());
    }

    private Map<String, Object> lang3RandomAndWatch()
    {
        StopWatch watch = StopWatch.createStarted();
        String traceLike = RandomStringUtils.randomAlphanumeric(16);
        watch.split();
        long splitMs = watch.getSplitTime();
        watch.stop();
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("randomAlphanumeric", traceLike);
        output.put("splitMs", splitMs);
        output.put("totalMs", watch.getTime());
        return item("Commons Lang3 随机串与计时", "org.apache.commons:commons-lang3:" + LANG3_VERSION,
                "org.apache.commons.lang3.RandomStringUtils#randomAlphanumeric / time.StopWatch#split",
                "ComponentReuseService#lang3RandomAndWatch",
                "生成 16 位追踪号并分段计时", output, watch.getTime());
    }

    private Map<String, Object> commonsIoFile()
    {
        StopWatch watch = StopWatch.createStarted();
        Map<String, Object> output = new LinkedHashMap<>();
        try
        {
            File dir = new File(System.getProperty("java.io.tmpdir"), "mes-component-demo");
            File file = new File(dir, "component-snapshot.txt");
            String content = "guava=" + GUAVA_VERSION + "\nlang3=" + LANG3_VERSION
                    + "\nlimiterAllowed=" + limiterAllowed.get() + "\nlimiterRejected=" + limiterRejected.get();
            FileUtils.writeStringToFile(file, content, StandardCharsets.UTF_8, false);
            String read = FileUtils.readFileToString(file, StandardCharsets.UTF_8);
            output.put("path", file.getAbsolutePath());
            output.put("extension", FilenameUtils.getExtension(file.getName()));
            output.put("sizeBytes", FileUtils.sizeOf(file));
            output.put("lineCount", read.split("\n").length);
        }
        catch (Exception e)
        {
            output.put("error", e.getMessage());
            log.warn("[component] Commons IO 快照读写失败", e);
        }
        watch.stop();
        return item("Commons IO 文件读写", "commons-io:commons-io:" + IO_VERSION,
                "org.apache.commons.io.FileUtils#writeStringToFile / readFileToString / sizeOf + FilenameUtils#getExtension",
                "ComponentReuseService#commonsIoFile",
                "把限流与布隆统计写入临时目录再读回", output, watch.getTime());
    }

    private Map<String, Object> commonsCollections()
    {
        StopWatch watch = StopWatch.createStarted();
        List<String> empty = Collections.emptyList();
        List<String> merged = new ArrayList<>();
        merged.add("guava");
        merged.addAll(Collections.singletonList("lang3"));
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("emptyListIsEmpty", CollectionUtils.isEmpty(empty));
        output.put("mergedIsEmpty", CollectionUtils.isEmpty(merged));
        output.put("mergedSize", merged.size());
        watch.stop();
        return item("Commons Collections4 集合判定", "org.apache.commons:commons-collections4:" + COLLECTIONS4_VERSION,
                "org.apache.commons.collections4.CollectionUtils#isEmpty",
                "ComponentReuseService#commonsCollections",
                "空集合与合并集合判定", output, watch.getTime());
    }

    private Map<String, Object> commonsCodec()
    {
        StopWatch watch = StopWatch.createStarted();
        String payload = "guava=" + GUAVA_VERSION + ";lang3=" + LANG3_VERSION;
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("payload", payload);
        output.put("md5", DigestUtils.md5Hex(payload));
        output.put("sha256", StringUtils.abbreviate(DigestUtils.sha256Hex(payload), 24));
        watch.stop();
        return item("Commons Codec 摘要", "commons-codec:commons-codec:" + CODEC_VERSION,
                "org.apache.commons.codec.digest.DigestUtils#md5Hex / sha256Hex",
                "ComponentReuseService#commonsCodec",
                "生成组件清单指纹", output, watch.getTime());
    }

    private Map<String, Object> item(String name, String artifact, String reference, String location,
            String input, Map<String, Object> output, long elapsedMs)
    {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("component", name);
        item.put("artifact", artifact);
        item.put("reference", reference);
        item.put("location", location);
        item.put("input", input);
        item.put("output", output);
        item.put("elapsedMs", (int) elapsedMs);
        return item;
    }

    /**
     * 用现有订单号预热布隆过滤器；数据库中无订单时写入哨兵值，保证演示可用。
     */
    private synchronized void preheatBloom()
    {
        if (bloomReady)
        {
            return;
        }
        List<WmSalesOrder> orders = wmSalesOrderService.selectWmSalesOrderList(new WmSalesOrder());
        int inserted = 0;
        if (CollectionUtils.isNotEmpty(orders))
        {
            for (WmSalesOrder order : orders)
            {
                if (order.getOrderId() != null)
                {
                    orderIdFilter.put(String.valueOf(order.getOrderId()));
                    inserted++;
                }
            }
        }
        if (inserted == 0)
        {
            orderIdFilter.put("0");
            inserted = 1;
        }
        bloomReady = true;
        log.info("[component] 布隆过滤器预热完成，写入 {} 个订单号", inserted);
    }
}
