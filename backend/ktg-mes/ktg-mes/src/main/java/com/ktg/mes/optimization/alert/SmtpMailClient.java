package com.ktg.mes.optimization.alert;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 轻量级零依赖 SMTP 邮件发送客户端（OPS-05 邮件告警通道）。
 *
 * <p>基于 JDK 标准 {@link Socket}/{@link SSLSocketFactory} 实现 RFC 5321/5322 核心协议：
 * 支持纯文本 TCP（25/1025）、STARTTLS（587）与直连 SSL/TLS（465），支持 AUTH LOGIN，
 * 主题与正文采用 UTF-8 Base64 编码，不引入额外第三方依赖，确保纯离线环境可稳定编译运行。</p>
 *
 * @author ktg
 */
public class SmtpMailClient
{
    public static class MailConfig
    {
        private String host;
        private int port = 465;
        private String username;
        private String password;
        private String from;
        private String to;
        private boolean ssl = true;
        private boolean starttls = false;
        private int timeoutMs = 5000;

        public String getHost()
        {
            return host;
        }

        public void setHost(String host)
        {
            this.host = host;
        }

        public int getPort()
        {
            return port;
        }

        public void setPort(int port)
        {
            this.port = port;
        }

        public String getUsername()
        {
            return username;
        }

        public void setUsername(String username)
        {
            this.username = username;
        }

        public String getPassword()
        {
            return password;
        }

        public void setPassword(String password)
        {
            this.password = password;
        }

        public String getFrom()
        {
            return from;
        }

        public void setFrom(String from)
        {
            this.from = from;
        }

        public String getTo()
        {
            return to;
        }

        public void setTo(String to)
        {
            this.to = to;
        }

        public boolean isSsl()
        {
            return ssl;
        }

        public void setSsl(boolean ssl)
        {
            this.ssl = ssl;
        }

        public boolean isStarttls()
        {
            return starttls;
        }

        public void setStarttls(boolean starttls)
        {
            this.starttls = starttls;
        }

        public int getTimeoutMs()
        {
            return timeoutMs;
        }

        public void setTimeoutMs(int timeoutMs)
        {
            this.timeoutMs = timeoutMs;
        }
    }

    public Map<String, Object> send(MailConfig config, String subject, String body)
    {
        Map<String, Object> result = new LinkedHashMap<>();
        long start = System.currentTimeMillis();
        result.put("channel", "smtp");
        if (config == null || isBlank(config.getHost()))
        {
            result.put("ok", false);
            result.put("error", "SMTP host 未配置");
            result.put("elapsedMs", 0L);
            return result;
        }
        List<String> recipients = parseRecipients(config.getTo());
        if (recipients.isEmpty())
        {
            result.put("ok", false);
            result.put("error", "收件人地址为空");
            result.put("elapsedMs", 0L);
            return result;
        }
        String sender = !isBlank(config.getFrom()) ? config.getFrom().trim()
                : (!isBlank(config.getUsername()) ? config.getUsername().trim() : "mes-alert@localhost");
        result.put("host", config.getHost().trim());
        result.put("port", config.getPort());
        result.put("from", sender);
        result.put("recipientCount", recipients.size());

        Socket socket = null;
        try
        {
            socket = openSocket(config);
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            BufferedWriter writer = new BufferedWriter(
                    new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));

            SmtpReply greeting = readReply(reader);
            expectCode(greeting, 220, "SMTP greeting");

            SmtpReply ehlo = command(writer, reader, "EHLO mes-alert");
            expectCode(ehlo, 250, "EHLO");

            if (!config.isSsl() && config.isStarttls())
            {
                SmtpReply tlsReply = command(writer, reader, "STARTTLS");
                expectCode(tlsReply, 220, "STARTTLS");
                SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                SSLSocket sslSocket = (SSLSocket) factory.createSocket(
                        socket, config.getHost().trim(), config.getPort(), true);
                sslSocket.setSoTimeout(config.getTimeoutMs());
                sslSocket.startHandshake();
                socket = sslSocket;
                reader = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                writer = new BufferedWriter(
                        new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
                ehlo = command(writer, reader, "EHLO mes-alert");
                expectCode(ehlo, 250, "EHLO(after STARTTLS)");
            }

            if (!isBlank(config.getUsername()))
            {
                SmtpReply authStart = command(writer, reader, "AUTH LOGIN");
                expectCode(authStart, 334, "AUTH LOGIN");
                SmtpReply userReply = command(writer, reader, base64(config.getUsername().trim()));
                expectCode(userReply, 334, "AUTH username");
                SmtpReply passReply = command(writer, reader,
                        base64(config.getPassword() == null ? "" : config.getPassword()));
                expectCode(passReply, 235, "AUTH password");
            }

            SmtpReply mailFrom = command(writer, reader, "MAIL FROM:<" + sanitizeHeader(sender) + ">");
            expectCode(mailFrom, 250, "MAIL FROM");

            for (String rcpt : recipients)
            {
                SmtpReply rcptReply = command(writer, reader, "RCPT TO:<" + sanitizeHeader(rcpt) + ">");
                if (rcptReply.code != 250 && rcptReply.code != 251)
                {
                    throw new IOException("RCPT TO failed: " + rcptReply.code + " " + rcptReply.message);
                }
            }

            SmtpReply dataStart = command(writer, reader, "DATA");
            expectCode(dataStart, 354, "DATA");

            String mime = buildMimeMessage(sender, recipients, subject, body);
            writer.write(mime);
            writer.write("\r\n.\r\n");
            writer.flush();

            SmtpReply dataDone = readReply(reader);
            expectCode(dataDone, 250, "DATA end");

            try
            {
                command(writer, reader, "QUIT");
            }
            catch (IOException ignore)
            {
                // 部分服务端在 DATA 结束后会主动断连，不影响已成功的投递
            }

            result.put("ok", true);
            result.put("smtpCode", dataDone.code);
            result.put("response", dataDone.message);
        }
        catch (Exception e)
        {
            result.put("ok", false);
            result.put("smtpCode", -1);
            result.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        finally
        {
            if (socket != null)
            {
                try
                {
                    socket.close();
                }
                catch (IOException ignore)
                {
                    // ignore close failure
                }
            }
            result.put("elapsedMs", System.currentTimeMillis() - start);
        }
        return result;
    }

    private Socket openSocket(MailConfig config) throws IOException
    {
        int timeout = config.getTimeoutMs() > 0 ? config.getTimeoutMs() : 5000;
        String host = config.getHost().trim();
        if (config.isSsl())
        {
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            Socket sslSocket = factory.createSocket();
            sslSocket.connect(new InetSocketAddress(host, config.getPort()), timeout);
            sslSocket.setSoTimeout(timeout);
            return sslSocket;
        }
        Socket plain = new Socket();
        plain.connect(new InetSocketAddress(host, config.getPort()), timeout);
        plain.setSoTimeout(timeout);
        return plain;
    }

    private SmtpReply command(BufferedWriter writer, BufferedReader reader, String line) throws IOException
    {
        writer.write(line);
        writer.write("\r\n");
        writer.flush();
        return readReply(reader);
    }

    private SmtpReply readReply(BufferedReader reader) throws IOException
    {
        StringBuilder sb = new StringBuilder();
        int code = -1;
        String line;
        while ((line = reader.readLine()) != null)
        {
            if (sb.length() > 0)
            {
                sb.append(" | ");
            }
            sb.append(line);
            if (line.length() >= 3 && Character.isDigit(line.charAt(0))
                    && Character.isDigit(line.charAt(1)) && Character.isDigit(line.charAt(2)))
            {
                code = Integer.parseInt(line.substring(0, 3));
                if (line.length() == 3 || line.charAt(3) == ' ')
                {
                    break;
                }
            }
        }
        if (code < 0)
        {
            throw new IOException("SMTP 连接提前关闭，未读到状态码");
        }
        return new SmtpReply(code, sb.toString());
    }

    private void expectCode(SmtpReply reply, int expected, String stage) throws IOException
    {
        if (reply.code != expected)
        {
            throw new IOException(stage + " failed: expected " + expected + ", got "
                    + reply.code + " (" + reply.message + ")");
        }
    }

    private String buildMimeMessage(String sender, List<String> recipients, String subject, String body)
    {
        String safeSubject = subject == null ? "MES 告警通知" : subject;
        String safeBody = body == null ? "" : body;
        StringBuilder mime = new StringBuilder();
        mime.append("From: <").append(sanitizeHeader(sender)).append(">\r\n");
        mime.append("To: ");
        for (int i = 0; i < recipients.size(); i++)
        {
            if (i > 0)
            {
                mime.append(", ");
            }
            mime.append("<").append(sanitizeHeader(recipients.get(i))).append(">");
        }
        mime.append("\r\n");
        mime.append("Subject: =?UTF-8?B?").append(base64(safeSubject)).append("?=\r\n");
        mime.append("MIME-Version: 1.0\r\n");
        mime.append("Content-Type: text/plain; charset=UTF-8\r\n");
        mime.append("Content-Transfer-Encoding: base64\r\n");
        mime.append("\r\n");
        mime.append(wrapBase64(base64(safeBody)));
        return mime.toString();
    }

    public static List<String> parseRecipients(String to)
    {
        List<String> list = new ArrayList<>();
        if (isBlank(to))
        {
            return list;
        }
        for (String part : to.split("[,;\\s]+"))
        {
            String trimmed = part.trim();
            if (!trimmed.isEmpty())
            {
                list.add(trimmed);
            }
        }
        return list;
    }

    private static String base64(String text)
    {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String wrapBase64(String encoded)
    {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < encoded.length(); i += 76)
        {
            if (i > 0)
            {
                sb.append("\r\n");
            }
            sb.append(encoded, i, Math.min(i + 76, encoded.length()));
        }
        return sb.toString();
    }

    private static String sanitizeHeader(String value)
    {
        return value.replace('\r', ' ').replace('\n', ' ').trim();
    }

    private static boolean isBlank(String value)
    {
        return value == null || value.trim().isEmpty();
    }

    private static final class SmtpReply
    {
        final int code;
        final String message;

        SmtpReply(int code, String message)
        {
            this.code = code;
            this.message = message;
        }
    }
}
