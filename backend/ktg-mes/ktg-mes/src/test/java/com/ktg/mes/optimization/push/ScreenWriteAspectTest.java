package com.ktg.mes.optimization.push;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

import com.ktg.mes.optimization.screen.ScreenSummaryService;
import com.ktg.mes.pro.mapper.ProFeedbackMapper;
import com.ktg.mes.pro.mapper.ProWorkorderMapper;
import com.ktg.mes.wm.mapper.WmMaterialStockMapper;
import com.ktg.mes.wm.mapper.WmSalesOrderMapper;

class ScreenWriteAspectTest
{
    private final ScreenEventPublisher publisher = new ScreenEventPublisher();
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ScreenSummaryService summary = mock(ScreenSummaryService.class);

    ScreenWriteAspectTest()
    {
        ReflectionTestUtils.setField(publisher, "stringRedisTemplate", redis);
        ReflectionTestUtils.setField(publisher, "screenSummaryService", summary);
    }

    @AfterEach
    void cleanup()
    {
        if (TransactionSynchronizationManager.isSynchronizationActive())
        {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private <T> T mapper(Class<T> type, int affected)
    {
        Object target = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> method.getReturnType() == int.class ? affected : null);
        AspectJProxyFactory factory = new AspectJProxyFactory(target);
        factory.addAspect(new ScreenWriteAspect(publisher));
        return factory.getProxy();
    }

    @Test
    void commitsOncePerDirtySectionAndSkipsUnchangedWrites()
    {
        TransactionSynchronizationManager.initSynchronization();
        WmMaterialStockMapper stock = mapper(WmMaterialStockMapper.class, 1);
        stock.addQuantityOnhand(1L, BigDecimal.ONE);
        stock.deductQuantityOnhandIfEnough(2L, BigDecimal.ONE.negate());
        mapper(ProFeedbackMapper.class, 0).updateProFeedback(null);
        mapper(ProFeedbackMapper.class, 1).insertProFeedback(null);
        mapper(ProWorkorderMapper.class, 1).updateProWorkorder(null);
        mapper(WmSalesOrderMapper.class, 1).deleteWmSalesOrderByOrderIds(new Long[]{1L});
        verifyNoInteractions(redis);
        assertEquals(4, TransactionSynchronizationManager.getSynchronizations().size());
        TransactionSynchronizationUtils.triggerAfterCommit();
        for (String section : new String[]{"stock", "workorder", "feedback", "sales"})
        {
            verify(summary).invalidate(section);
            verify(redis).convertAndSend(eq(ScreenEventPublisher.CHANNEL), contains("\"type\":\"" + section + "\""));
        }
        verifyNoMoreInteractions(redis, summary);
    }

    @Test
    void rollbackDoesNotPublish()
    {
        TransactionSynchronizationManager.initSynchronization();
        mapper(ProFeedbackMapper.class, 1).updateProFeedback(null);
        TransactionSynchronizationUtils.triggerAfterCompletion(
                org.springframework.transaction.support.TransactionSynchronization.STATUS_ROLLED_BACK);
        verifyNoInteractions(redis);
    }

    @Test
    void zeroRowOrReadOnlyAccessDoesNotTriggerRefresh()
    {
        ProFeedbackMapper mapper = mapper(ProFeedbackMapper.class, 0);
        mapper.updateProFeedback(null);
        mapper.selectProFeedbackList(null);
        verifyNoInteractions(redis, summary);
    }
}
