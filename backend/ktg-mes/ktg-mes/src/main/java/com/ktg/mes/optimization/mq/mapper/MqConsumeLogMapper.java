package com.ktg.mes.optimization.mq.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import com.ktg.mes.optimization.mq.MqConsumeLog;

/**
 * 消费幂等日志 Mapper（MQ-02）。
 */
@Mapper
public interface MqConsumeLogMapper
{
    String COLUMNS = "id, message_id as messageId, queue_name as queueName, status, detail, create_time as createTime";

    @Insert("insert ignore into mes_mq_consume_log(message_id, queue_name, status, detail) "
            + "values(#{messageId}, #{queueName}, #{status}, #{detail})")
    int insertIgnore(@Param("messageId") String messageId, @Param("queueName") String queueName,
            @Param("status") String status, @Param("detail") String detail);

    @Update("update mes_mq_consume_log set status = #{status}, detail = #{detail} where message_id = #{messageId}")
    int updateStatus(@Param("messageId") String messageId, @Param("status") String status,
            @Param("detail") String detail);

    @Select("select " + COLUMNS + " from mes_mq_consume_log where message_id = #{messageId}")
    MqConsumeLog selectByMessageId(@Param("messageId") String messageId);

    @Select("select count(*) from mes_mq_consume_log")
    int countAll();

    @Select("select count(*) from mes_mq_consume_log where status = #{status}")
    int countByStatus(@Param("status") String status);
}
