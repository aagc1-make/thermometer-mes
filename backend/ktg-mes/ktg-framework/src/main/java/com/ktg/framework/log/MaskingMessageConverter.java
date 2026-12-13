package com.ktg.framework.log;

import java.util.regex.Pattern;

import ch.qos.logback.classic.pattern.ClassicConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

/**
 * 日志脱敏转换器（SEC-01）。
 *
 * <p>把日志中的密码、token、密钥等敏感字段替换为 {@code ***}，
 * 防止排障日志或演示投屏泄露凭证。在 logback.xml 中通过
 * {@code %maskedMsg} 使用。</p>
 *
 * @author ktg
 */
public class MaskingMessageConverter extends ClassicConverter
{
    /** password=xxx / "password":"xxx" / password: xxx */
    private static final Pattern PASSWORD = Pattern.compile(
            "(?i)(\"?(?:password|passwd|pwd|oldPassword|newPassword)\"?\\s*[:=]\\s*)(\"[^\"]*\"|[^,;&}\\s]+)");

    /** token / authorization / secretKey / accessKey */
    private static final Pattern TOKEN = Pattern.compile(
            "(?i)(\"?(?:token|authorization|secretKey|accessKey|apiKey)\"?\\s*[:=]\\s*)(\"[^\"]*\"|[^,;&}\\s]+)");

    /** Bearer xxx 形式的请求头 */
    private static final Pattern BEARER = Pattern.compile("(?i)(Bearer\\s+)[A-Za-z0-9._\\-]+");

    @Override
    public String convert(ILoggingEvent event)
    {
        String message = event.getFormattedMessage();
        if (message == null || message.isEmpty())
        {
            return message;
        }
        String masked = PASSWORD.matcher(message).replaceAll("$1***");
        masked = TOKEN.matcher(masked).replaceAll("$1***");
        masked = BEARER.matcher(masked).replaceAll("$1***");
        return masked;
    }
}
