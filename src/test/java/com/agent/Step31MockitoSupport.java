package com.agent;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper;
import com.baomidou.mybatisplus.extension.service.IService;
import org.apache.ibatis.builder.MapperBuilderAssistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Step 31 测试辅助：用真实 {@link LambdaQueryChainWrapper} + Mock {@link BaseMapper}
 * 隔离 MyBatis-Plus 链式查询，避免整体 Mock 链式对象导致与真实 ORM 行为脱节。
 *
 * <p>仅在测试 JVM 内为实体初始化 MyBatis-Plus 元数据；不修改生产代码或 Spring 配置。
 */
@SuppressWarnings({"unchecked", "rawtypes"})
final class Step31MockitoSupport {

    private Step31MockitoSupport() {
    }

    /** 幂等初始化实体 {@code TableInfo}，供 Lambda 方法引用解析列名。 */
    static synchronized void initEntity(Class<?> entityClass) {
        if (TableInfoHelper.getTableInfo(entityClass) == null) {
            MybatisConfiguration configuration = new MybatisConfiguration();
            MapperBuilderAssistant assistant =
                    new MapperBuilderAssistant(configuration, "step31-" + entityClass.getName());
            TableInfoHelper.initTableInfo(assistant, entityClass);
        }
    }

    static <T> BaseMapper<T> mockMapper(Class<?> entityClass) {
        initEntity(entityClass);
        return (BaseMapper<T>) mock(BaseMapper.class);
    }

    /** Service 的 {@code lambdaQuery()} 返回真实链式 Wrapper，底层挂 Mock BaseMapper。 */
    static void stubLambdaQuery(IService service, BaseMapper mapper) {
        when(service.lambdaQuery()).thenAnswer(invocation -> new LambdaQueryChainWrapper(mapper));
    }

    static LambdaQueryWrapper<?> captureQuery(Wrapper<?> wrapper) {
        assertThat(wrapper).isInstanceOf(LambdaQueryWrapper.class);
        return (LambdaQueryWrapper<?>) wrapper;
    }

    /** 同时检查查询条件列与参数绑定值，避免只看 SQL 字符串。 */
    static void assertFiltersBy(LambdaQueryWrapper<?> wrapper, String column, Object value) {
        assertThat(wrapper.getSqlSegment())
                .as("查询条件应包含列 %s", column)
                .contains(column);
        assertThat(wrapper.getParamNameValuePairs().values())
                .as("查询参数应绑定服务端上下文提供的值")
                .contains(value);
    }
}
