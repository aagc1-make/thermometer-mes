package com.ktg.framework.aspectj;

import java.util.Objects;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.ktg.common.annotation.DataSource;
import com.ktg.common.enums.DataSourceType;
import com.ktg.common.utils.StringUtils;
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

        if (StringUtils.isNotNull(dataSource))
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
            // 销毁数据源 在执行方法之后
            DynamicDataSourceContextHolder.clearDataSourceType();
        }
    }

    /**
     * 判断目标方法（或其声明类）是否带事务注解
     */
    private boolean isTransactional(ProceedingJoinPoint point)
    {
        MethodSignature signature = (MethodSignature) point.getSignature();
        if (AnnotatedElementUtils.hasAnnotation(signature.getMethod(), Transactional.class))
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
        DataSource dataSource = AnnotationUtils.findAnnotation(signature.getMethod(), DataSource.class);
        if (Objects.nonNull(dataSource))
        {
            return dataSource;
        }

        return AnnotationUtils.findAnnotation(signature.getDeclaringType(), DataSource.class);
    }
}
