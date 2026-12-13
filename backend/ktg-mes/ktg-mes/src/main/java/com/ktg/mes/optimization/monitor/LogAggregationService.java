package com.ktg.mes.optimization.monitor;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import com.ktg.common.core.domain.AjaxResult;

/**
 * 跨实例日志聚合（OPS-03）。
 *
 * <p>三个后端各自写本地日志；本服务先查当前实例，再通过内网 HTTP 拉取其他实例的
 * `/monitor/logs/local-search`，把结果合并后返回。这样从 Nginx 任意入口都能按 traceId
 * 查到真正处理请求的那个实例的日志。</p>
 */
@Service
public class LogAggregationService
{
    @Autowired
    private LogAnalysisService logAnalysisService;

    @Autowired
    private Environment environment;

    private final RestTemplate restTemplate = new RestTemplate();

    public Map<String, Object> search(String traceId, String keyword, String level, int limit)
    {
        return aggregate("search", traceId, keyword, level, limit, "lines");
    }

    public Map<String, Object> topErrors(int top)
    {
        return aggregate("top-errors", null, null, null, top, "items");
    }

    public Map<String, Object> topTraces(int top)
    {
        return aggregate("top-traces", null, null, null, top, "items");
    }

    private Map<String, Object> aggregate(String action, String traceId, String keyword, String level, int limit,
            String listKey)
    {
        List<Map<String, Object>> instances = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        Map<String, Integer> counter = new LinkedHashMap<>();
        Map<String, String> samples = new LinkedHashMap<>();
        int scanned = 0;

        Map<String, Object> local = local(action, traceId, keyword, level, limit);
        scanned += intValue(local.get("scannedLines"));
        instances.add(instance("local", "UP", local));
        merge(local, listKey, lines, counter, samples);

        String peers = peers();
        if (peers != null && !peers.trim().isEmpty())
        {
            for (String peer : peers.split(","))
            {
                String base = peer.trim();
                if (base.isEmpty())
                {
                    continue;
                }
                try
                {
                    Map<String, Object> remote = callPeer(base, action, traceId, keyword, level, limit);
                    if (remote != null)
                    {
                        scanned += intValue(remote.get("scannedLines"));
                        instances.add(instance(base, "UP", remote));
                        merge(remote, listKey, lines, counter, samples);
                    }
                }
                catch (Exception e)
                {
                    Map<String, Object> down = new LinkedHashMap<>();
                    down.put("scannedLines", 0);
                    instances.add(instance(base, "DOWN", down));
                }
            }
            if (lines.size() > limit)
            {
                lines = new ArrayList<>(lines.subList(0, limit));
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("peers", peers);
        result.put("instances", instances);
        result.put("scannedLines", scanned);
        if ("lines".equals(listKey))
        {
            result.put("matched", lines.size());
            result.put("lines", lines);
        }
        else
        {
            String itemKey = "top-errors".equals(action) ? "error" : "traceId";
            List<Map<String, Object>> items = counter.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .limit(limit)
                    .collect(ArrayList::new, (list, entry) -> {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put(itemKey, entry.getKey());
                        item.put("count", entry.getValue());
                        item.put("sample", samples.get(entry.getKey()));
                        list.add(item);
                    }, ArrayList::addAll);
            result.put("items", items);
        }
        return result;
    }

    private String peers()
    {
        String value = environment.getProperty("MES_LOG_PEERS");
        if (value == null || value.trim().isEmpty())
        {
            value = environment.getProperty("mes.log.peers", "");
        }
        return value == null ? "" : value;
    }

    private Map<String, Object> local(String action, String traceId, String keyword, String level, int limit)
    {
        if ("top-errors".equals(action))
        {
            return logAnalysisService.topErrors(limit);
        }
        if ("top-traces".equals(action))
        {
            return logAnalysisService.topTraces(limit);
        }
        return logAnalysisService.search(traceId, keyword, level, limit);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> callPeer(String base, String action, String traceId, String keyword, String level,
            int limit)
    {
        String url = base.replaceAll("/+$", "") + "/mes/optimization/monitor/logs/local-" + action
                + "?limit=" + limit + "&top=" + limit;
        if (traceId != null)
        {
            url += "&traceId=" + encode(traceId);
        }
        if (keyword != null)
        {
            url += "&keyword=" + encode(keyword);
        }
        if (level != null)
        {
            url += "&level=" + encode(level);
        }

        HttpHeaders headers = new HttpHeaders();
        String authorization = currentAuthorization();
        if (authorization != null)
        {
            headers.set("Authorization", authorization);
        }
        ResponseEntity<AjaxResult> response = restTemplate.exchange(url, HttpMethod.GET,
                new HttpEntity<>(headers), AjaxResult.class);
        AjaxResult body = response.getBody();
        if (body == null || body.get("data") == null)
        {
            return null;
        }
        return (Map<String, Object>) body.get("data");
    }

    @SuppressWarnings("unchecked")
    private void merge(Map<String, Object> source, String listKey, List<String> lines,
            Map<String, Integer> counter, Map<String, String> samples)
    {
        if ("lines".equals(listKey))
        {
            Object value = source.get("lines");
            if (value instanceof List)
            {
                for (Object line : (List<Object>) value)
                {
                    lines.add(String.valueOf(line));
                }
            }
            return;
        }
        Object value = source.get("items");
        if (value instanceof List)
        {
            for (Object item : (List<Object>) value)
            {
                if (!(item instanceof Map))
                {
                    continue;
                }
                Map<String, Object> entry = (Map<String, Object>) item;
                Object key = entry.containsKey("error") ? entry.get("error") : entry.get("traceId");
                if (key == null)
                {
                    continue;
                }
                String text = String.valueOf(key);
                counter.merge(text, intValue(entry.get("count")), Integer::sum);
                Object sample = entry.get("sample");
                if (sample != null)
                {
                    samples.putIfAbsent(text, String.valueOf(sample));
                }
            }
        }
    }

    private Map<String, Object> instance(String name, String status, Map<String, Object> data)
    {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("instance", name);
        item.put("status", status);
        item.put("scannedLines", intValue(data.get("scannedLines")));
        return item;
    }

    private String currentAuthorization()
    {
        try
        {
            ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            return attributes == null ? null : attributes.getRequest().getHeader("Authorization");
        }
        catch (Exception e)
        {
            return null;
        }
    }

    private int intValue(Object value)
    {
        if (value instanceof Number)
        {
            return ((Number) value).intValue();
        }
        try
        {
            return value == null ? 0 : Integer.parseInt(String.valueOf(value));
        }
        catch (NumberFormatException e)
        {
            return 0;
        }
    }

    private String encode(String value)
    {
        try
        {
            return URLEncoder.encode(value, "UTF-8");
        }
        catch (UnsupportedEncodingException e)
        {
            return value;
        }
    }
}
