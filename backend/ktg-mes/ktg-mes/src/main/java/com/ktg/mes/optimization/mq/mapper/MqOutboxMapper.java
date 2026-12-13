package com.ktg.mes.optimization.mq.mapper;

import java.util.Date;
import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import com.ktg.mes.optimization.mq.MqOutbox;

/**
 * Outbox 本地消息表 Mapper（MQ-03）。
 */
@Mapper
public interface MqOutboxMapper
{
    String COLUMNS = "id, message_id as messageId, event_type as eventType, exchange, routing_key as routingKey, "
            + "payload, status, retry_count as retryCount, next_retry_time as nextRetryTime, "
            + "last_error as lastError, create_time as createTime";

    @Insert("insert into mes_mq_outbox(message_id, event_type, exchange, routing_key, payload, status, retry_count, create_time) "
            + "values(#{messageId}, #{eventType}, #{exchange}, #{routingKey}, #{payload}, #{status}, 0, now())")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(MqOutbox outbox);

    @Select("select " + COLUMNS + " from mes_mq_outbox where message_id = #{messageId}")
    MqOutbox selectByMessageId(@Param("messageId") String messageId);

    @Select("select " + COLUMNS + " from mes_mq_outbox order by id desc limit #{limit}")
    List<MqOutbox> selectRecent(@Param("limit") int limit);

    @Select("select " + COLUMNS + " from mes_mq_outbox "
            + "where status in ('NEW', 'FAILED') and (next_retry_time is null or next_retry_time <= now()) "
            + "order by id limit #{limit}")
    List<MqOutbox> selectPending(@Param("limit") int limit);

    @Update("update mes_mq_outbox set status = 'SENT', last_error = null where id = #{id}")
    int markSent(@Param("id") Long id);

    @Update("update mes_mq_outbox set status = 'FAILED', retry_count = retry_count + 1, "
            + "next_retry_time = #{nextRetryTime}, last_error = #{error} where id = #{id}")
    int markFailed(@Param("id") Long id, @Param("nextRetryTime") Date nextRetryTime, @Param("error") String error);

    @Update("update mes_mq_outbox set status = 'NEW', next_retry_time = null where id = #{id}")
    int resetToNew(@Param("id") Long id);

    @Update("update mes_mq_outbox set status = 'NEW', next_retry_time = null where status = 'FAILED'")
    int resetAllFailed();

    @Select("select count(*) from mes_mq_outbox where status = #{status}")
    int countByStatus(@Param("status") String status);

    @Select("select count(*) from mes_mq_outbox")
    int countAll();
}
