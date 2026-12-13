package com.ktg.mes.optimization.monitor;

import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 日志分析（OPS-03）：按 traceId / 关键字 / 级别检索，并输出错误 TopN 与 traceId TopN。
 *
 * <p>直接读取 logback 落盘的 `sys-info.log`、`sys-error.log`，只加载文件尾部 2MB，
 * 避免日志膨胀后拖垮内存。</p>
 */
@Service
public class LogAnalysisService
{
    private static final long MAX_BYTES = 2L * 1024 * 1024;

    private static final int MAX_LINES = 50000;

    private static final Pattern TRACE_ID = Pattern.compile("\\[([0-9a-f]{16})\\]");

    @Value("${mes.log.analysis.dir:logs}")
    private String logDirectory;

    public Map<String, Object> search(String traceId, String keyword, String level, int limit)
    {
        int max = Math.max(1, Math.min(limit, 200));
        List<String> files = logFiles();
        List<String> matched = new ArrayList<>();
        int scanned = 0;
        for (String file : files)
        {
            for (String line : tailLines(file))
            {
                scanned++;
                if (!matches(line, traceId, keyword, level))
                {
                    continue;
                }
                matched.add(line);
                if (matched.size() >= max)
                {
                    break;
                }
            }
            if (matched.size() >= max)
            {
                break;
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("files", files);
        result.put("scannedLines", scanned);
        result.put("matched", matched.size());
        result.put("lines", matched);
        return result;
    }

    public Map<String, Object> topErrors(int top)
    {
        int size = Math.max(1, Math.min(top, 50));
        Map<String, Integer> counter = new LinkedHashMap<>();
        Map<String, String> samples = new LinkedHashMap<>();
        int scanned = 0;
        for (String file : logFiles())
        {
            for (String line : tailLines(file))
            {
                scanned++;
                int index = line.indexOf(" ERROR ");
                if (index < 0)
                {
                    continue;
                }
                String message = line.substring(index + 7).trim();
                if (message.length() > 120)
                {
                    message = message.substring(0, 120);
                }
                counter.merge(message, 1, Integer::sum);
                samples.putIfAbsent(message, line);
            }
        }
        return ranking(scanned, counter, samples, size, "error");
    }

    public Map<String, Object> topTraces(int top)
    {
        int size = Math.max(1, Math.min(top, 50));
        Map<String, Integer> counter = new LinkedHashMap<>();
        Map<String, String> samples = new LinkedHashMap<>();
        int scanned = 0;
        for (String file : logFiles())
        {
            for (String line : tailLines(file))
            {
                scanned++;
                Matcher matcher = TRACE_ID.matcher(line);
                if (matcher.find())
                {
                    String traceId = matcher.group(1);
                    counter.merge(traceId, 1, Integer::sum);
                    samples.putIfAbsent(traceId, line);
                }
            }
        }
        return ranking(scanned, counter, samples, size, "traceId");
    }

    private Map<String, Object> ranking(int scanned, Map<String, Integer> counter, Map<String, String> samples,
            int limit, String type)
    {
        List<Map<String, Object>> items = counter.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(limit)
                .map(entry -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put(type, entry.getKey());
                    item.put("count", entry.getValue());
                    item.put("sample", samples.get(entry.getKey()));
                    return item;
                })
                .collect(Collectors.toList());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("files", logFiles());
        result.put("scannedLines", scanned);
        result.put("items", items);
        return result;
    }

    private boolean matches(String line, String traceId, String keyword, String level)
    {
        String lower = line.toLowerCase();
        if (notBlank(traceId) && !lower.contains(traceId.toLowerCase()))
        {
            return false;
        }
        if (notBlank(keyword) && !lower.contains(keyword.toLowerCase()))
        {
            return false;
        }
        return !notBlank(level) || line.contains(" " + level.toUpperCase() + " ");
    }

    private boolean notBlank(String value)
    {
        return value != null && !value.trim().isEmpty();
    }

    private List<String> logFiles()
    {
        List<String> files = new ArrayList<>();
        for (String name : new String[] { "sys-info.log", "sys-error.log" })
        {
            Path path = Paths.get(logDirectory, name);
            if (Files.exists(path))
            {
                files.add(path.toString());
            }
        }
        return files;
    }

    private List<String> tailLines(String file)
    {
        try
        {
            Path path = Paths.get(file);
            long size = Files.size(path);
            long from = Math.max(0, size - MAX_BYTES);
            byte[] buffer = new byte[(int) (size - from)];
            try (RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r"))
            {
                raf.seek(from);
                raf.readFully(buffer);
            }
            String content = new String(buffer, StandardCharsets.UTF_8);
            String[] lines = content.split("\\r?\\n");
            List<String> result = new ArrayList<>();
            int start = from > 0 ? 1 : 0;
            for (int i = start; i < lines.length; i++)
            {
                if (!lines[i].isEmpty())
                {
                    result.add(lines[i]);
                }
            }
            if (result.size() > MAX_LINES)
            {
                return new ArrayList<>(result.subList(result.size() - MAX_LINES, result.size()));
            }
            return result;
        }
        catch (Exception ignore)
        {
            return new ArrayList<>();
        }
    }
}
