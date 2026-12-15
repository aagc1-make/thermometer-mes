package com.ktg.mes.optimization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import com.ktg.common.cache.MesCacheManager;
import com.ktg.mes.optimization.diag.EnvSelfCheckService;

class EnvSelfCheckServiceTest
{
    @Test
    void checksConfiguredTcpEndpointWhenMqEnabled() throws Exception
    {
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
        {
            MockEnvironment env = new MockEnvironment()
                    .withProperty("mes.mq.enabled", "true")
                    .withProperty("spring.rabbitmq.host", "127.0.0.1")
                    .withProperty("spring.rabbitmq.port", String.valueOf(listener.getLocalPort()));
            assertEquals("UP", rabbitCheck(env).get("status"));
        }
    }

    @Test
    void skipsDisabledMqRegardlessOfLegacySwitch()
    {
        MockEnvironment env = new MockEnvironment().withProperty("spring.rabbitmq.enabled", "true");
        assertEquals("SKIP", rabbitCheck(env).get("status"));
        env.setProperty("mes.mq.enabled", "false");
        assertEquals("mes.mq.enabled=false", rabbitCheck(env).get("detail"));
    }

    private Map<?, ?> rabbitCheck(MockEnvironment env)
    {
        EnvSelfCheckService service = new EnvSelfCheckService();
        ReflectionTestUtils.setField(service, "environment", env);
        ReflectionTestUtils.setField(service, "mesCacheManager", mock(MesCacheManager.class));
        List<?> components = (List<?>) service.check().get("components");
        return components.stream().map(item -> (Map<?, ?>) item)
                .filter(item -> "rabbitmq".equals(item.get("name")))
                .findFirst().orElseThrow(AssertionError::new);
    }
}
