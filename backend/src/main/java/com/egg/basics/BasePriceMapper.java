package com.egg.basics;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface BasePriceMapper extends BaseMapper<BasePrice> {

    /** 同一天同一规格重复录入是覆盖：靠（price_date, spec_id）唯一键，一条语句、不先查后写。 */
    @Insert("INSERT INTO base_price (price_date, spec_id, base_price, updated_by, updated_at) "
            + "VALUES (#{date}, #{specId}, #{price}, #{by}, #{at}) "
            + "ON DUPLICATE KEY UPDATE base_price = #{price}, updated_by = #{by}, updated_at = #{at}")
    void upsert(@Param("date") LocalDate date, @Param("specId") long specId, @Param("price") BigDecimal price,
            @Param("by") Long by, @Param("at") LocalDateTime at);

    /** 基准价变动，复位所有规则：删掉这一天、这个规格所有规则单独改过的行情价（rule_price），返回删了几条。 */
    @Delete("DELETE rp FROM rule_price rp JOIN pricing_rule r ON r.id = rp.rule_id "
            + "WHERE rp.price_date = #{date} AND r.spec_id = #{specId}")
    int resetRules(@Param("date") LocalDate date, @Param("specId") long specId);

    /** 这个规格有几条规则（收购、发货、停用的都算），它们这一天的行情价都跟随这个基准价。 */
    @Select("SELECT COUNT(*) FROM pricing_rule WHERE spec_id = #{specId}")
    int countRules(@Param("specId") long specId);
}
