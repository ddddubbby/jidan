package com.egg.auth;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * platform_admin 不分公司（TenantConfig.SHARED_TABLES），多租户插件不给它加条件，不用设 TenantContext。
 * 登录与认人的规则照 {@link AccountMapper}：token 复用，直接改库换了 password_hash 后旧 token 作废（多租户方案第 6 节）。
 */
@Mapper
public interface PlatformAdminMapper extends BaseMapper<PlatformAdmin> {

    @Select("SELECT * FROM platform_admin WHERE phone = #{phone}")
    PlatformAdmin findByPhone(@Param("phone") String phone);

    @Select("SELECT * FROM platform_admin WHERE token = #{token} AND token_pwd_hash = password_hash")
    PlatformAdmin findByToken(@Param("token") String token);

    /** 同 {@link AccountMapper#touchLogin}：token 要写在 token_pwd_hash 前面。 */
    @Update("UPDATE platform_admin SET token = CASE WHEN token <> '' AND token_pwd_hash = password_hash THEN token ELSE #{token} END, "
            + "token_pwd_hash = password_hash, last_login_at = NOW() WHERE id = #{id}")
    void touchLogin(@Param("id") long id, @Param("token") String token);
}
