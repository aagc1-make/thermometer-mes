package com.ktg.framework.log;

import java.util.regex.Pattern;

import org.apache.logging.log4j.core.Core;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.rewrite.RewritePolicy;
import org.apache.logging.log4j.core.config.plugins.Plugin;
import org.apache.logging.log4j.core.config.plugins.PluginFactory;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.message.SimpleMessage;

/**
 * 日志脱敏改写策略（SEC-01，COMP-01 切换 Log4j2 后重写）。
 *
 * <p>在事件进入任何 Appender 之前，把日志正文中的密码、token、密钥等敏感字段替换为
 * {@code ***}。因为作用在 {@code RewriteAppender} 上，控制台、文本文件、JSON 文件三路输出
 * 都拿到脱敏后的正文，不会出现“文本脱敏、JSON 明文”的漏口。</p>
 *
 * <p>在 log4j2-spring.xml 中的用法：</p>
 * <pre>
 * &lt;RewriteAppender name="masked"&gt;
 *     &lt;MaskingRewritePolicy/&gt;
 *     &lt;AppenderRef ref="console"/&gt;
 * &lt;/RewriteAppender&gt;
 * </pre>
 *
 * @author ktg
 */
@Plugin(name = "MaskingRewritePolicy", category = Core.CATEGORY_NAME,
        elementType = "rewritePolicy", printObject = true)
public final class MaskingRewritePolicy implements RewritePolicy
{
    /** password=xxx / "password":"xxx" / password: xxx */
    private static final Pattern PASSWORD = Pattern.compile(
            "(?i)(\"?(?:password|passwd|pwd|oldPassword|newPassword)\"?\\s*[:=]\\s*)(\"[^\"]*\"|[^,;&}\\s]+)");

    /** token / authorization / secretKey / accessKey */
    private static final Pattern TOKEN = Pattern.compile(
            "(?i)(\"?(?:token|authorization|secretKey|accessKey|apiKey)\"?\\s*[:=]\\s*)(\"[^\"]*\"|[^,;&}\\s]+)");

    /** Bearer xxx 形式的请求头 */
    private static final Pattern BEARER = Pattern.compile("(?i)(Bearer\\s+)[A-Za-z0-9._\\-]+");

    private MaskingRewritePolicy()
    {
    }

    @PluginFactory
    public static MaskingRewritePolicy createPolicy()
    {
        return new MaskingRewritePolicy();
    }

    @Override
    public LogEvent rewrite(LogEvent source)
    {
        if (source == null || source.getMessage() == null)
        {
            return source;
        }
        String message = source.getMessage().getFormattedMessage();
        if (message == null || message.isEmpty())
        {
            return source;
        }
        String masked = mask(message);
        if (masked.equals(message))
        {
            return source;
        }
        return new Log4jLogEvent.Builder(source).setMessage(new SimpleMessage(masked)).build();
    }

    /**
     * 对单条日志正文做脱敏，供单元测试直接调用。
     *
     * @param message 原始日志正文
     * @return 脱敏后的正文
     */
    public static String mask(String message)
    {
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
