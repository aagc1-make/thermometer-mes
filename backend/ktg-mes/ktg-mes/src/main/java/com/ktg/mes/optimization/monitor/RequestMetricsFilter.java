package com.ktg.mes.optimization.monitor;

import java.io.IOException;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 请求指标采集过滤器（OPS-01）：每个 HTTP 请求结束后记录路径、状态码与耗时。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestMetricsFilter implements Filter
{
    @Autowired
    private RequestMetrics requestMetrics;

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException
    {
        long start = System.currentTimeMillis();
        try
        {
            chain.doFilter(request, response);
        }
        finally
        {
            if (request instanceof HttpServletRequest && response instanceof HttpServletResponse)
            {
                HttpServletRequest httpRequest = (HttpServletRequest) request;
                HttpServletResponse httpResponse = (HttpServletResponse) response;
                requestMetrics.record(httpRequest.getRequestURI(), httpResponse.getStatus(),
                        System.currentTimeMillis() - start);
            }
        }
    }
}
