package com.ktg.mes.optimization.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.HandlerMapping;

class RequestMetricsTest
{
    @Test
    void rollingWindowDropsExpiredSamplesAndReusesSlot()
    {
        Clock clock = mock(Clock.class);
        when(clock.millis()).thenReturn(100000L);
        RequestMetrics metrics = new RequestMetrics(clock, 1000L);
        metrics.record("/slow", 500, 1000L);
        when(clock.millis()).thenReturn(159000L);
        metrics.record("/fast", 200, 100L);
        Map<String, Object> latency = metrics.latency();
        assertEquals(1000L, latency.get("maxMs"));
        assertEquals(550D, latency.get("avgMs"));
        assertEquals(1L, latency.get("slowCount"));
        when(clock.millis()).thenReturn(160000L);
        assertEquals(100L, metrics.latency().get("maxMs"));
        assertEquals(0L, metrics.latency().get("slowCount"));
        IntStream.range(0, 600).parallel().forEach(i -> metrics.record("/fast", 200, 50L));
        assertEquals(601L, metrics.latency().get("requests"));
        assertEquals(10L, metrics.qpsLast60s());
        assertEquals(60L, metrics.qpsLast10s());
        assertEquals(1L, metrics.serverErrors());
        when(clock.millis()).thenReturn(220000L);
        assertEquals(0L, metrics.latency().get("requests"));
    }

    @Test
    void servletCapturesOnlyMappingTemplateAndHidesUnmappedPaths() throws Exception
    {
        RequestMetrics metrics = new RequestMetrics(Clock.systemUTC(), 1000L);
        RequestMetricsFilter filter = new RequestMetricsFilter();
        ReflectionTestUtils.setField(filter, "requestMetrics", metrics);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/order/secret");
        filter.doFilter(request, new MockHttpServletResponse(), (req, resp) ->
                req.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/order/{code}"));
        filter.doFilter(new MockHttpServletRequest("GET", "/nonexistent/secret"),
                new MockHttpServletResponse(), (req, resp) -> { });
        Map<String, Long> paths = metrics.topPaths(10);
        assertEquals(2, paths.size());
        assertEquals(1L, paths.get("/order/{code}"));
        assertEquals(1L, paths.get("/{unmapped}"));
    }
}
