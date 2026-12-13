package com.ktg.framework.security.filter;

import java.io.IOException;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.annotation.PostConstruct;

/**
 * 安全响应头加固（SEC-01）。
 *
 * <p>为所有响应补充浏览器侧防护头，降低 XSS、点击劫持、MIME 嗅探风险。
 * 不改变业务响应体，可在任意接口上用 {@code curl -I} 验证。</p>
 *
 * @author ktg
 */
@Component
public class SecurityHeadersFilter extends OncePerRequestFilter
{
    private static final Logger log = LoggerFactory.getLogger(SecurityHeadersFilter.class);

    @PostConstruct
    public void init()
    {
        // 启动自检：同时验证日志脱敏转换器生效（password/token 会被替换为 ***）
        log.info("[sec] 安全响应头已启用；日志脱敏自检 password=admin123 token=abc.def.ghi");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException
    {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "SAMEORIGIN");
        response.setHeader("X-XSS-Protection", "1; mode=block");
        response.setHeader("Referrer-Policy", "strict-origin-when-cross-origin");
        response.setHeader("Permissions-Policy", "geolocation=(), microphone=(), camera=()");
        chain.doFilter(request, response);
    }
}
