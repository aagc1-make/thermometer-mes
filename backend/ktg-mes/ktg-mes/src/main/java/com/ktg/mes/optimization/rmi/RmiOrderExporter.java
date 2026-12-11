package com.ktg.mes.optimization.rmi;

import java.rmi.Naming;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 启动/停止 RMI 订单查询服务。
 *
 * <p>默认关闭，通过 mes.rmi.enabled=true 打开；端口与服务名可配置。
 * 多实例部署时只有开启该开关的实例会占用 1099，绑定失败只记录告警，不影响主应用。</p>
 */
@Component
@ConditionalOnProperty(name = "mes.rmi.enabled", havingValue = "true")
public class RmiOrderExporter
{
    private static final Logger log = LoggerFactory.getLogger(RmiOrderExporter.class);

    private final OrderQueryRemoteImpl orderQueryRemote;

    @Value("${mes.rmi.port:1099}")
    private int port;

    @Value("${mes.rmi.service-name:OrderQueryService}")
    private String serviceName;

    private OrderQueryRemote stub;

    public RmiOrderExporter(OrderQueryRemoteImpl orderQueryRemote)
    {
        this.orderQueryRemote = orderQueryRemote;
    }

    @PostConstruct
    public void start()
    {
        try
        {
            Registry registry;
            try
            {
                registry = LocateRegistry.createRegistry(port);
            }
            catch (RemoteException alreadyExists)
            {
                registry = LocateRegistry.getRegistry(port);
            }
            stub = (OrderQueryRemote) UnicastRemoteObject.exportObject(orderQueryRemote, 0);
            Naming.rebind("rmi://127.0.0.1:" + port + "/" + serviceName, stub);
            log.info("RMI 订单查询服务已启动: rmi://127.0.0.1:{}/{}", port, serviceName);
        }
        catch (Exception e)
        {
            log.warn("RMI 订单查询服务启动失败（不影响主应用）: {}", e.getMessage());
        }
    }

    @PreDestroy
    public void stop()
    {
        try
        {
            Naming.unbind("rmi://127.0.0.1:" + port + "/" + serviceName);
        }
        catch (Exception ignored)
        {
            // 服务未成功绑定或注册表已停止时忽略
        }
        try
        {
            if (stub != null)
            {
                UnicastRemoteObject.unexportObject(stub, true);
            }
        }
        catch (Exception ignored)
        {
            // 已失效的远程对象忽略
        }
    }
}
