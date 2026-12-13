package com.ktg.mes.rabbitmq;

import java.util.HashMap;
import java.util.Map;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.config.RetryInterceptorBuilder;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.retry.RejectAndDontRequeueRecoverer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.ktg.mes.optimization.mq.MqConstants;

import lombok.extern.slf4j.Slf4j;

@Slf4j
@Configuration
public class RabbitMqConfig {

    /**
     * 设备事件上报队列（MQ-04）
     */
    @Bean
    public Queue deviceEventQueue() {
        return new Queue(MqConstants.DEVICE_QUEUE);
    }

    /**
     * RabbitMQ默认的topic交换机
     * @return
     */
    @Bean
    public TopicExchange topicExchange() {
        return new TopicExchange(MqConstants.DEVICE_EXCHANGE);
    }

    /**
     * 绑定队列和交换机
     * @param topicExchange
     * @param deviceEventQueue
     * @return
     */
    @Bean
    public Binding bindingDeviceEventQueue(TopicExchange topicExchange, Queue deviceEventQueue) {
        return BindingBuilder.bind(deviceEventQueue).to(topicExchange).with(MqConstants.DEVICE_ROUTING_KEY);
    }

    // ------------------------------------------------------------------
    // MQ-01 ~ MQ-03：订单确认异步链路、死信队列
    // ------------------------------------------------------------------

    @Bean
    public TopicExchange orderExchange() {
        return new TopicExchange(MqConstants.ORDER_EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange orderDeadLetterExchange() {
        return new DirectExchange(MqConstants.ORDER_DLX, true, false);
    }

    /**
     * 业务队列：失败消息经 DLX 转入死信队列，不回到原队列造成死循环
     */
    @Bean
    public Queue orderConfirmQueue() {
        Map<String, Object> args = new HashMap<>();
        args.put("x-dead-letter-exchange", MqConstants.ORDER_DLX);
        args.put("x-dead-letter-routing-key", MqConstants.ORDER_DLQ_ROUTING_KEY);
        return new Queue(MqConstants.ORDER_QUEUE, true, false, false, args);
    }

    @Bean
    public Queue orderDeadLetterQueue() {
        return new Queue(MqConstants.ORDER_DLQ, true);
    }

    @Bean
    public Binding bindingOrderConfirmQueue(TopicExchange orderExchange, Queue orderConfirmQueue) {
        return BindingBuilder.bind(orderConfirmQueue).to(orderExchange).with(MqConstants.ORDER_ROUTING_KEY);
    }

    @Bean
    public Binding bindingOrderDeadLetterQueue(DirectExchange orderDeadLetterExchange, Queue orderDeadLetterQueue) {
        return BindingBuilder.bind(orderDeadLetterQueue).to(orderDeadLetterExchange)
                .with(MqConstants.ORDER_DLQ_ROUTING_KEY);
    }

    /**
     * 消费端重试：本地重试 3 次（0.5s 起、2 倍退避、上限 2s），仍失败则 reject 进死信队列
     */
    @Bean
    public SimpleRabbitListenerContainerFactory mesListenerContainerFactory(ConnectionFactory connectionFactory) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setDefaultRequeueRejected(false);
        factory.setConcurrentConsumers(2);
        factory.setMaxConcurrentConsumers(4);
        factory.setAdviceChain(RetryInterceptorBuilder.stateless()
                .maxAttempts(3)
                .backOffOptions(500, 2.0, 2000)
                .recoverer(new RejectAndDontRequeueRecoverer())
                .build());
        return factory;
    }
}
