package com.ktg.framework.security.filter;

import java.io.IOException;
import java.util.UUID;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 全链路 TraceId 过滤器（COMP-01）。
 *
 * <p>每个请求生成 16 位 TraceId（允许上游通过 {@code X-Trace-Id} 传入并透传），
 * 写入 MDC 供日志 pattern 输出，同时在响应头回传，便于按 TraceId 串联全链路日志。</p>
 *
 * @author ktg
 */
@Component
public class TraceIdFilter extends OncePerRequestFilter
{
    public static final String TRACE_ID = "traceId";

    public static final String TRACE_HEADER = "X-Trace-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException
    {
        String traceId = request.getHeader(TRACE_HEADER);
        if (traceId == null || traceId.trim().isEmpty())
        {
            traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        MDC.put(TRACE_ID, traceId);
        response.setHeader(TRACE_HEADER, traceId);
        try
        {
            chain.doFilter(request, response);
        }
        finally
        {
            MDC.remove(TRACE_ID);
        }
    }
}
