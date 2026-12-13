package com.ktg.mes.optimization.ws;

import org.apache.cxf.Bus;
import org.apache.cxf.jaxws.EndpointImpl;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.xml.ws.Endpoint;

/**
 * 显式发布订单查询 WebService 端点。
 *
 * <p>CXF Spring Boot 只负责注册 CXFServlet（cxf.path=/ws），
 * JAX-WS 端点需要以 Endpoint Bean 的形式发布，
 * 最终地址为 {@code http://localhost:8080/ws/order?wsdl}。</p>
 */
@Configuration
public class CxfEndpointConfig {

    @Bean
    public Endpoint orderWebServiceEndpoint(Bus bus, OrderWebServiceImpl orderWebService) {
        EndpointImpl endpoint = new EndpointImpl(bus, orderWebService);
        endpoint.publish("/order");
        return endpoint;
    }
}
