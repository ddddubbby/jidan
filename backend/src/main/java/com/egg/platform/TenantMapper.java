package com.egg.platform;

import java.time.LocalDateTime;
import java.util.List;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface TenantMapper extends BaseMapper<Tenant> {

    /** 平台列表的一行：账号只数启用的；好生意每一项只查填没填，不取出值。 */
    class Row {
        public Long id;
        public String name;
        public Boolean enabled;
        public Integer adminCount;
        public Integer scaleCount;
        public LocalDateTime lastLoginAt;
        public Boolean hasAppKey;
        public Boolean hasAppSecret;
        public Boolean hasBookId;
        public Boolean hasCertificate;
        public Boolean hasOpenToken;
    }

    /**
     * id 为 null 时列出全部公司。要跨公司数 account，平台请求也没有当前公司，所以不加公司条件（多租户方案 5.3）。
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT t.id, t.name, t.enabled,"
            + " (SELECT COUNT(*) FROM account a WHERE a.tenant_id = t.id AND a.role = 'ADMIN' AND a.enabled = 1) AS admin_count,"
            + " (SELECT COUNT(*) FROM account a WHERE a.tenant_id = t.id AND a.role = 'SCALE' AND a.enabled = 1) AS scale_count,"
            + " (SELECT MAX(a.last_login_at) FROM account a WHERE a.tenant_id = t.id) AS last_login_at,"
            + " IFNULL(TRIM(c.app_key), '') <> '' AS has_app_key,"
            + " IFNULL(TRIM(c.app_secret), '') <> '' AS has_app_secret,"
            + " IFNULL(TRIM(c.book_id), '') <> '' AS has_book_id,"
            + " IFNULL(TRIM(c.certificate), '') <> '' AS has_certificate,"
            + " IFNULL(TRIM(c.open_token), '') <> '' AS has_open_token"
            + " FROM tenant t LEFT JOIN tenant_chanjet c ON c.tenant_id = t.id"
            + " WHERE #{id} IS NULL OR t.id = #{id} ORDER BY t.id")
    List<Row> summaries(@Param("id") Long id);
}
