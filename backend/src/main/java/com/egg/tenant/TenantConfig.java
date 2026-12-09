package com.egg.tenant;

import java.util.Locale;
import java.util.Set;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;

import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 数据按公司隔离（多租户方案 5.1）：MyBatis-Plus 的多租户插件给经过 MyBatis 的每条 SQL 加上
 * {@code tenant_id = 当前公司}，查询、修改、删除加在条件里，插入时补上 tenant_id 列（含 ON DUPLICATE KEY UPDATE）。
 * 当前公司取自 {@link TenantContext}，取不到就抛异常。
 * INSERT 里已经写了 tenant_id 的，插件不补，以写的值为准；所以业务代码不给实体的 tenantId 赋值，交给插件。
 * <p>
 * 插件管不到直接用 JdbcTemplate 的地方，各自手工带 tenant_id（方案 5.2）；
 * 不经登录又要碰租户表的 Mapper 方法标 {@code @InterceptorIgnore(tenantLine = "true")}（方案 5.3）。
 * 自己写的多表 SQL 每张表都要起别名：插件给有别名的表加 {@code 别名.tenant_id}，没别名的加不带前缀的 {@code tenant_id}。
 */
@Configuration
public class TenantConfig {

    /** 不分公司的表：公司本身、平台层、Flyway 的记录。其余每张表都有 tenant_id，{@code TenantTablesTest} 守着。 */
    public static final Set<String> SHARED_TABLES =
            Set.of("tenant", "tenant_chanjet", "platform_admin", "flyway_schema_history");

    @Bean
    MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor chain = new MybatisPlusInterceptor();
        chain.addInnerInterceptor(new TenantLineInnerInterceptor(new TenantLineHandler() {
            @Override
            public Expression getTenantId() {
                return new LongValue(TenantContext.current());
            }

            @Override
            public boolean ignoreTable(String tableName) {
                // SQL 里写的表名可能带反引号，比如 `option`
                return SHARED_TABLES.contains(tableName.replace("`", "").toLowerCase(Locale.ROOT));
            }
        }));
        return chain;
    }
}
