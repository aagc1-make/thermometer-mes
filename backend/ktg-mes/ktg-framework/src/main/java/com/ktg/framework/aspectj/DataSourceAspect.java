package com.ktg.framework.aspectj;

import java.lang.reflect.Method;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.ktg.common.annotation.DataSource;
import com.ktg.common.enums.DataSourceType;
import com.ktg.framework.datasource.DynamicDataSourceContextHolder;

/**
 * 多数据源处理
 * 
 * @author ruoyi
 */
@Aspect
@Order(1)
@Component
public class DataSourceAspect
{
    protected Logger logger = LoggerFactory.getLogger(getClass());

    @Pointcut("@annotation(com.ktg.common.annotation.DataSource)"
            + "|| @within(com.ktg.common.annotation.DataSource)")
    public void dsPointCut()
    {

    }

    @Around("dsPointCut()")
    public Object around(ProceedingJoinPoint point) throws Throwable
    {
        DataSource dataSource = getDataSource(point);

        String previous = DynamicDataSourceContextHolder.getDataSourceType();
        if (dataSource != null)
        {
            // 事务方法在 doBegin 取连接时 isActualTransactionActive() 仍为 false，
            // 因此必须在切面层强制主库，否则 @DataSource(SLAVE)+@Transactional 会把事务连接绑到从库（DB-02）
            String dataSourceType = isTransactional(point) ? DataSourceType.MASTER.name() : dataSource.value().name();
            DynamicDataSourceContextHolder.setDataSourceType(dataSourceType);
        }

        try
        {
            return point.proceed();
        }
        finally
        {
            if (previous == null)
            {
                DynamicDataSourceContextHolder.clearDataSourceType();
            }
            else
            {
                DynamicDataSourceContextHolder.setDataSourceType(previous);
            }
        }
    }

    /**
     * 判断目标方法（或其声明类）是否带事务注解
     */
    private boolean isTransactional(ProceedingJoinPoint point)
    {
        MethodSignature signature = (MethodSignature) point.getSignature();
        if (AnnotatedElementUtils.hasAnnotation(targetMethod(point), Transactional.class)
                || AnnotatedElementUtils.hasAnnotation(signature.getMethod(), Transactional.class))
        {
            return true;
        }
        return AnnotatedElementUtils.hasAnnotation(signature.getDeclaringType(), Transactional.class)
                || AnnotatedElementUtils.hasAnnotation(point.getTarget().getClass(), Transactional.class);
    }

    /**
     * 获取需要切换的数据源
     */
    public DataSource getDataSource(ProceedingJoinPoint point)
    {
        MethodSignature signature = (MethodSignature) point.getSignature();
        DataSource dataSource = AnnotationUtils.findAnnotation(targetMethod(point), DataSource.class);
        if (dataSource == null)
        {
            dataSource = AnnotationUtils.findAnnotation(signature.getMethod(), DataSource.class);
        }
        return dataSource != null ? dataSource : AnnotationUtils.findAnnotation(point.getTarget().getClass(), DataSource.class);
    }

    // JDK 代理的签名指向接口，读写路由及事务注解通常声明在实现方法上。
    private Method targetMethod(ProceedingJoinPoint point)
    {
        Method method = ((MethodSignature) point.getSignature()).getMethod();
        return AopUtils.getMostSpecificMethod(method, point.getTarget().getClass());
    }
}
