package com.ktg.mes.optimization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import com.ktg.common.cache.MesCacheManager;
import com.ktg.mes.optimization.alert.AlertNotifyService;
import com.ktg.mes.optimization.monitor.RequestMetrics;
import com.ktg.mes.optimization.db.ReplicaDelayMonitor;
import com.ktg.mes.optimization.monitor.SlowSqlService;
import com.sun.net.httpserver.HttpServer;

/**
 * OPS-05 告警通知单元测试：覆盖 SMTP 邮件通道、Webhook+SMTP 双通道、冷却抑制与无通道日志兜底。
 */
class AlertNotifyServiceTest
{
    @Test
    void smtpChannelDeliversAlertWithAuthLogin() throws Exception
    {
        try (FakeSmtpServer smtp = new FakeSmtpServer())
        {
            MockEnvironment env = new MockEnvironment()
                    .withProperty("mes.alert.enabled", "true")
                    .withProperty("mes.alert.mail.enabled", "true")
                    .withProperty("mes.alert.mail.host", "127.0.0.1")
                    .withProperty("mes.alert.mail.port", String.valueOf(smtp.getPort()))
                    .withProperty("mes.alert.mail.username", "ops-bot@mes.local")
                    .withProperty("mes.alert.mail.password", "s3cr3t")
                    .withProperty("mes.alert.mail.from", "ops-bot@mes.local")
                    .withProperty("mes.alert.mail.to", "oncall@mes.local,lead@mes.local")
                    .withProperty("mes.alert.mail.ssl", "false")
                    .withProperty("mes.alert.mail.starttls", "false");

            AlertNotifyService service = buildService(env, healthyReplica(), noSlowSql());

            Map<String, Object> delivery = service.test(null, null, "SMTP 联调", "主从同步告警演练");
            assertEquals(Boolean.TRUE, delivery.get("ok"));
            assertEquals("mail", delivery.get("channel"));
            assertEquals(250, delivery.get("smtpCode"));
            assertEquals(2, delivery.get("recipientCount"));

            assertEquals(1, smtp.receivedMessages.size());
            String raw = smtp.receivedMessages.get(0);
            assertTrue(smtp.authUsers.contains("ops-bot@mes.local"));
            assertTrue(raw.contains("Content-Type: text/plain; charset=UTF-8"));
            assertTrue(decodeBase64Body(raw).contains("主从同步告警演练"));

            Map<String, Object> status = service.status();
            assertEquals(Boolean.TRUE, status.get("mailConfigured"));
            assertEquals("smtp-mail", status.get("channel"));
            assertEquals(1L, status.get("mailSentCount"));
            assertEquals(0L, status.get("mailFailedCount"));
            assertEquals("on***@mes.local,le***@mes.local", status.get("mailTo"));
        }
    }

    @Test
    void dualChannelWebhookAndSmtpWithCooldown() throws Exception
    {
        List<String> webhookBodies = new CopyOnWriteArrayList<>();
        HttpServer webhookServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        webhookServer.createContext("/hook", exchange ->
        {
            byte[] buf = new byte[4096];
            int n = exchange.getRequestBody().read(buf);
            webhookBodies.add(n > 0 ? new String(buf, 0, n, StandardCharsets.UTF_8) : "");
            byte[] resp = "{\"code\":0}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        webhookServer.start();

        try (FakeSmtpServer smtp = new FakeSmtpServer())
        {
            String hookUrl = "http://127.0.0.1:" + webhookServer.getAddress().getPort() + "/hook";
            MockEnvironment env = new MockEnvironment()
                    .withProperty("mes.alert.enabled", "true")
                    .withProperty("mes.alert.webhook", hookUrl)
                    .withProperty("mes.alert.cooldown-seconds", "300")
                    .withProperty("mes.alert.slow-sql-ms", "1000")
                    .withProperty("mes.alert.slow-sql-count", "1")
                    .withProperty("mes.alert.mail.enabled", "true")
                    .withProperty("mes.alert.mail.host", "127.0.0.1")
                    .withProperty("mes.alert.mail.port", String.valueOf(smtp.getPort()))
                    .withProperty("mes.alert.mail.from", "alert@mes.local")
                    .withProperty("mes.alert.mail.to", "dba@mes.local")
                    .withProperty("mes.alert.mail.ssl", "false");

            AlertNotifyService service = buildService(env, healthyReplica(), slowSql(1450L));

            Map<String, Object> first = service.checkNow();
            Map<?, ?> slowFirst = (Map<?, ?>) first.get("slowSql");
            assertEquals(Boolean.TRUE, slowFirst.get("triggered"));
            Map<?, ?> notifyFirst = (Map<?, ?>) slowFirst.get("notify");
            assertEquals(Boolean.FALSE, notifyFirst.get("cooldownHit"));
            assertEquals("webhook+mail", notifyFirst.get("channel"));
            assertEquals(Boolean.TRUE, notifyFirst.get("ok"));
            assertEquals(1, webhookBodies.size());
            assertEquals(1, smtp.receivedMessages.size());

            // 冷却期内二次巡检不再重复发送
            Map<String, Object> second = service.checkNow();
            Map<?, ?> slowSecond = (Map<?, ?>) second.get("slowSql");
            Map<?, ?> notifySecond = (Map<?, ?>) slowSecond.get("notify");
            assertEquals(Boolean.TRUE, notifySecond.get("cooldownHit"));
            assertEquals(1, webhookBodies.size());
            assertEquals(1, smtp.receivedMessages.size());
        }
        finally
        {
            webhookServer.stop(0);
        }
    }

    @Test
    void fallbackToLogWhenNoChannelConfigured() throws Exception
    {
        MockEnvironment env = new MockEnvironment().withProperty("mes.alert.enabled", "true");
        AlertNotifyService service = buildService(env, healthyReplica(), noSlowSql());

        Map<String, Object> result = service.test(null, null, "兜底演练", "无外部通道");
        assertEquals(Boolean.TRUE, result.get("ok"));
        assertEquals("log", result.get("channel"));

        Map<String, Object> status = service.status();
        assertFalse(Boolean.TRUE.equals(status.get("webhookConfigured")));
        assertFalse(Boolean.TRUE.equals(status.get("mailConfigured")));
        assertTrue(String.valueOf(status.get("fallback")).contains("SMTP"));
    }

    @Test
    void scheduledCacheWindowIgnoresManualChecksAndAllowsRecovery() throws Exception
    {
        AlertNotifyService service = buildService(new MockEnvironment(), healthyReplica(), noSlowSql());
        MesCacheManager cache = mock(MesCacheManager.class);
        inject(service, "cacheManager", cache);
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("enabled", true);
        stats.put("lookups", 19L);
        stats.put("hits", 0L);
        when(cache.stats()).thenReturn(stats);
        assertTrue(section(service.checkNow(), "cacheHitRate").containsKey("skipped"));

        stats.put("lookups", 20L);
        stats.put("hits", 16L);
        assertEquals(false, section(service.checkNow(), "cacheHitRate").get("triggered"));
        service.scheduledCheck();
        stats.put("lookups", 40L);
        stats.put("hits", 31L);
        Map<?, ?> low = section(service.checkNow(), "cacheHitRate");
        assertEquals(0.75D, low.get("hitRate"));
        assertEquals(true, low.get("triggered"));
        assertEquals("cache-hit-rate", section(low, "notify").get("type"));
        service.scheduledCheck();
        assertEquals(true, section(section(section(service.status(), "lastCheck"), "cacheHitRate"), "notify")
                .get("cooldownHit"));
        stats.put("lookups", 60L);
        stats.put("hits", 51L);
        assertEquals(false, section(service.checkNow(), "cacheHitRate").get("triggered"));
        stats.put("enabled", false);
        assertEquals("缓存已关闭", section(service.checkNow(), "cacheHitRate").get("skipped"));
    }

    @Test
    void latencyUsesConfiguredBoundaryAndDisabledChecksDoNotDeliver() throws Exception
    {
        MockEnvironment env = new MockEnvironment().withProperty("mes.alert.enabled", "false")
                .withProperty("mes.alert.http-slow-ms", "350").withProperty("mes.alert.http-slow-count", "2");
        AlertNotifyService service = buildService(env, healthyReplica(), noSlowSql());
        RequestMetrics metrics = new RequestMetrics(env);
        inject(service, "requestMetrics", metrics);
        metrics.record("/list", 200, 349L);
        metrics.record("/list", 200, 350L);
        assertEquals(false, section(service.checkNow(), "httpLatency").get("triggered"));
        metrics.record("/items/123?name=private", 200, 500L);
        Map<?, ?> high = section(service.checkNow(), "httpLatency");
        assertEquals(true, high.get("triggered"));
        assertEquals("/items/{id}", high.get("slowestPath"));
        assertEquals("告警通知已关闭", section(high, "notify").get("skipped"));
        assertEquals(Collections.emptyList(), service.status().get("recent"));
    }

    @Test
    void replicaAlertChecksThresholdThreadsMasterAndCooldown() throws Exception
    {
        ReplicaDelayMonitor replica = mock(ReplicaDelayMonitor.class);
        Map<String, Object> snapshot = new LinkedHashMap<>();
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("healthy", true);
        node.put("delaySeconds", 2L);
        snapshot.put("nodes", Collections.singletonMap("SLAVE1", node));
        when(replica.snapshot()).thenReturn(snapshot);
        AlertNotifyService service = buildService(new MockEnvironment(), replica, noSlowSql());
        assertEquals(false, section(service.checkNow(), "replica").get("triggered"));
        node.put("delaySeconds", 3L);
        Map<?, ?> delay = section(service.checkNow(), "replica");
        assertEquals(true, delay.get("triggered"));
        assertEquals("replica-delay", section(delay, "notify").get("type"));
        node.put("delaySeconds", 0L);
        node.put("sqlThreadRunning", false);
        assertEquals(true, section(section(service.checkNow(), "replica"), "notify").get("cooldownHit"));
        node.put("sqlThreadRunning", true);
        snapshot.put("masterDown", true);
        assertEquals(true, section(service.checkNow(), "replica").get("triggered"));
        snapshot.put("masterDown", false);
        assertEquals(false, section(service.checkNow(), "replica").get("triggered"));
    }

    private Map<?, ?> section(Map<?, ?> data, String key)
    {
        return (Map<?, ?>) data.get(key);
    }

    private AlertNotifyService buildService(MockEnvironment env, ReplicaDelayMonitor replica, SlowSqlService slowSql)
            throws Exception
    {
        AlertNotifyService service = new AlertNotifyService();
        inject(service, "environment", env);
        inject(service, "replicaDelayMonitor", replica);
        inject(service, "slowSqlService", slowSql);
        inject(service, "requestMetrics", new RequestMetrics(env));
        inject(service, "cacheManager", mock(MesCacheManager.class));
        return service;
    }

    private ReplicaDelayMonitor healthyReplica()
    {
        ReplicaDelayMonitor monitor = mock(ReplicaDelayMonitor.class);
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("masterDown", false);
        snapshot.put("nodes", Collections.emptyMap());
        when(monitor.snapshot()).thenReturn(snapshot);
        return monitor;
    }

    private SlowSqlService noSlowSql()
    {
        SlowSqlService slowSql = mock(SlowSqlService.class);
        Map<String, Object> top = new LinkedHashMap<>();
        top.put("slowSqlCount", 0);
        top.put("top", Collections.emptyList());
        when(slowSql.top(1)).thenReturn(top);
        return slowSql;
    }

    private SlowSqlService slowSql(long maxMs)
    {
        SlowSqlService slowSql = mock(SlowSqlService.class);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("maxMs", maxMs);
        item.put("sql", "SELECT SLEEP(1.5)");
        Map<String, Object> top = new LinkedHashMap<>();
        top.put("slowSqlCount", 1);
        top.put("top", Collections.singletonList(item));
        when(slowSql.top(1)).thenReturn(top);
        return slowSql;
    }

    private static void inject(Object target, String fieldName, Object value) throws Exception
    {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static String decodeBase64Body(String rawMime)
    {
        int sep = rawMime.indexOf("\r\n\r\n");
        if (sep < 0)
        {
            return rawMime;
        }
        String b64 = rawMime.substring(sep + 4).replaceAll("\\s+", "");
        return new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
    }

    private static final class FakeSmtpServer implements AutoCloseable
    {
        private final ServerSocket serverSocket;
        private final ExecutorService executor = Executors.newSingleThreadExecutor();
        private final List<String> receivedMessages = new CopyOnWriteArrayList<>();
        private final List<String> authUsers = new CopyOnWriteArrayList<>();
        private volatile boolean closed;

        FakeSmtpServer() throws IOException
        {
            this.serverSocket = new ServerSocket(0);
            executor.submit(this::acceptLoop);
        }

        int getPort()
        {
            return serverSocket.getLocalPort();
        }

        private void acceptLoop()
        {
            while (!closed)
            {
                try (Socket client = serverSocket.accept())
                {
                    handleClient(client);
                }
                catch (IOException e)
                {
                    if (closed)
                    {
                        return;
                    }
                }
            }
        }

        private void handleClient(Socket client) throws IOException
        {
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
            BufferedWriter out = new BufferedWriter(
                    new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8));
            writeLine(out, "220 mock-smtp.local ESMTP ready");
            String line;
            while ((line = in.readLine()) != null)
            {
                String upper = line.toUpperCase();
                if (upper.startsWith("EHLO") || upper.startsWith("HELO"))
                {
                    writeLine(out, "250-mock-smtp.local");
                    writeLine(out, "250 AUTH LOGIN");
                }
                else if (upper.equals("AUTH LOGIN"))
                {
                    writeLine(out, "334 VXNlcm5hbWU6");
                    String userB64 = in.readLine();
                    if (userB64 != null)
                    {
                        authUsers.add(new String(Base64.getDecoder().decode(userB64.trim()), StandardCharsets.UTF_8));
                    }
                    writeLine(out, "334 UGFzc3dvcmQ6");
                    in.readLine();
                    writeLine(out, "235 2.7.0 Authentication successful");
                }
                else if (upper.startsWith("MAIL FROM:") || upper.startsWith("RCPT TO:"))
                {
                    writeLine(out, "250 2.1.0 OK");
                }
                else if (upper.equals("DATA"))
                {
                    writeLine(out, "354 End data with <CR><LF>.<CR><LF>");
                    List<String> lines = new ArrayList<>();
                    String dataLine;
                    while ((dataLine = in.readLine()) != null && !".".equals(dataLine))
                    {
                        lines.add(dataLine);
                    }
                    receivedMessages.add(String.join("\r\n", lines));
                    writeLine(out, "250 2.0.0 Queued");
                }
                else if (upper.equals("QUIT"))
                {
                    writeLine(out, "221 2.0.0 Bye");
                    break;
                }
                else
                {
                    writeLine(out, "250 OK");
                }
            }
        }

        private static void writeLine(BufferedWriter out, String text) throws IOException
        {
            out.write(text);
            out.write("\r\n");
            out.flush();
        }

        @Override
        public void close() throws IOException
        {
            closed = true;
            serverSocket.close();
            executor.shutdownNow();
        }
    }
}
