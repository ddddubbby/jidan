package com.egg.auth;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AccountMapper extends BaseMapper<Account> {

    /**
     * 登录时按手机号找账号，连同所属公司是否启用。这时还不知道是哪家公司，不加公司条件（多租户方案 5.3）；
     * 手机号全系统唯一。
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT a.*, t.enabled AS tenant_enabled FROM account a INNER JOIN tenant t ON t.id = a.tenant_id"
            + " WHERE a.phone = #{phone}")
    Account findByPhone(@Param("phone") String phone);

    /**
     * 按 token 认人，连同所属公司是否启用；同样还不知道是哪家公司。查不到即无效：token 不对或已清空、
     * 账号已停用、签发后密码哈希变了（多租户方案第 6 节）。公司停用不在条件里，由调用方据此给出原因。
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT a.*, t.enabled AS tenant_enabled FROM account a INNER JOIN tenant t ON t.id = a.tenant_id"
            + " WHERE a.token = #{token} AND a.enabled = 1 AND a.token_pwd_hash = a.password_hash")
    Account findByToken(@Param("token") String token);

    /**
     * 已有 token 且签发时的密码哈希就是现在的，才沿用（同一账号多台设备登录互不影响）；否则写入新的，
     * 并记下现在的密码哈希（多租户方案第 6 节）。一条语句完成，两台设备同时首次登录也只会留下一个。
     * 空字符串也算“没有”：手工建表或导数据时 token 列可能是 ''。
     * MySQL 按书写顺序赋值，后面的赋值看到的是前面改过的值，所以 token 要写在 token_pwd_hash 前面。
     */
    @Update("UPDATE account SET token = CASE WHEN token <> '' AND token_pwd_hash = password_hash THEN token ELSE #{token} END, "
            + "token_pwd_hash = password_hash, last_login_at = NOW() WHERE id = #{id}")
    void touchLogin(@Param("id") long id, @Param("token") String token);

    /**
     * 重置密码与停用启用都走这里：改字段的同时清空 token，该账号在所有设备上立即失效（BE-05）。
     * by 是改动人的账号 id；平台管理员改的传 null（平台管理员不是账号）。
     */
    @Update("UPDATE account SET password_hash = COALESCE(#{hash}, password_hash), enabled = COALESCE(#{enabled}, enabled), "
            + "token = NULL, updated_by = #{by}, updated_at = NOW() WHERE id = #{id}")
    void changeAndRevoke(@Param("id") long id, @Param("hash") String hash, @Param("enabled") Boolean enabled,
            @Param("by") Long by);
}
