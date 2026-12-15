package com.ktg.mes.optimization.push;

import java.util.Collections;

import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;

/**
 * 监听业务表写入，覆盖 HTTP、异步生成工单和出入库过账等调用路径。
 * 只广播受影响的分区，不在公共 WebSocket 中传递业务明细。
 */
@Aspect
@Component
public class ScreenWriteAspect
{
    private final ScreenEventPublisher publisher;

    public ScreenWriteAspect(ScreenEventPublisher publisher)
    {
        this.publisher = publisher;
    }

    @AfterReturning(pointcut = "execution(int com.ktg.mes.pro.mapper.ProWorkorderMapper.*ProWorkorder*(..))"
            + " || execution(int com.ktg.mes.pro.mapper.ProWorkorderMapper.incrementProduced(..))", returning = "rows")
    public void workorder(int rows)
    {
        changed("workorder", rows);
    }

    @AfterReturning(pointcut = "execution(int com.ktg.mes.pro.mapper.ProFeedbackMapper.*ProFeedback*(..))", returning = "rows")
    public void feedback(int rows)
    {
        changed("feedback", rows);
    }

    @AfterReturning(pointcut = "execution(int com.ktg.mes.wm.mapper.WmMaterialStockMapper.*(..))", returning = "rows")
    public void stock(int rows)
    {
        changed("stock", rows);
    }

    @AfterReturning(pointcut = "execution(int com.ktg.mes.wm.mapper.WmSalesOrderMapper.*WmSalesOrder*(..))", returning = "rows")
    public void sales(int rows)
    {
        changed("sales", rows);
    }

    private void changed(String section, int rows)
    {
        if (rows > 0)
        {
            publisher.publish(section, "changed", Collections.emptyMap());
        }
    }
}
