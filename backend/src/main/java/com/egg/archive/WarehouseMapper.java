package com.egg.archive;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface WarehouseMapper extends BaseMapper<Warehouse> {

    /** 按好生意编码覆盖更新；MySQL 5.5 没有行别名 AS v，改重复写参数。 */
    @Insert("INSERT INTO warehouse (hs_code, name, synced_at) VALUES (#{code}, #{name}, #{at}) "
            + "ON DUPLICATE KEY UPDATE name = #{name}, synced_at = #{at}")
    void upsert(@Param("code") String code, @Param("name") String name, @Param("at") LocalDateTime at);
}
