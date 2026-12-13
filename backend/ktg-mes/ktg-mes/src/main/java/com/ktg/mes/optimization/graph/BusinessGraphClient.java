package com.ktg.mes.optimization.graph;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Neo4j HTTP 客户端（GRAPH-00）。
 *
 * <p>复用知识库同一套 `mes.ai.graph.*` 配置，走 Neo4j 5 的 `/db/{database}/query/v2`
 * 查询接口，避免新增离线仓库中不存在的 neo4j-java-driver 依赖。</p>
 */
@Component
public class BusinessGraphClient
{
    @Autowired
    private Environment environment;

    @Autowired
    private ObjectMapper objectMapper;

    public boolean configured()
    {
        return !baseUrl().isEmpty();
    }

    public String endpoint()
    {
        String base = baseUrl();
        if (base.isEmpty())
        {
            return "";
        }
        return base + "/db/" + database() + "/query/v2";
    }

    public JsonNode query(String statement, Map<String, Object> parameters) throws IOException
    {
        if (!configured())
        {
            throw new IOException("Neo4j 未配置（MES_NEO4J_URL 为空）");
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(endpoint()).openConnection();
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(2500);
        connection.setReadTimeout(8000);
        connection.setRequestProperty("Content-Type", "application/json");
        String password = environment.getProperty("mes.ai.graph.password", "");
        if (!password.isEmpty())
        {
            String user = environment.getProperty("mes.ai.graph.user", "neo4j");
            String token = Base64.getEncoder()
                    .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
            connection.setRequestProperty("Authorization", "Basic " + token);
        }
        try
        {
            connection.setDoOutput(true);
            Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("statement", statement);
            body.put("parameters", parameters == null ? new java.util.LinkedHashMap<>() : parameters);
            try (OutputStream out = connection.getOutputStream())
            {
                objectMapper.writeValue(out, body);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300)
            {
                throw new IOException("Neo4j HTTP " + status);
            }
            try (InputStream in = connection.getInputStream();
                 BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)))
            {
                JsonNode root = objectMapper.readTree(reader);
                if (root.path("errors").size() > 0)
                {
                    throw new IOException("Neo4j: " + root.path("errors").path(0).path("code").asText("query failed"));
                }
                return root.path("data").path("values");
            }
        }
        finally
        {
            connection.disconnect();
        }
    }

    private String baseUrl()
    {
        String value = environment.getProperty("mes.ai.graph.url", "");
        return value == null ? "" : value.trim().replaceAll("/+$", "");
    }

    private String database()
    {
        return environment.getProperty("mes.ai.graph.database", "neo4j");
    }
}
