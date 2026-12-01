package com.egg.pricing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 规则单独改过的行情价，按（规则, 规格, 日期）存取：规格是改价时规则所属的规格。
 * 复位（保存基准价时删掉同日同规格的行）在 {@code BasePriceMapper.resetRules}。
 */
@Mapper
public interface RulePriceMapper {

    /** 同一条规则同一规格同一天重复改是覆盖，靠主键一条语句写完。 */
    @Insert("INSERT INTO rule_price (price_date, spec_id, rule_id, price, updated_by, updated_at) "
            + "VALUES (#{date}, #{specId}, #{ruleId}, #{price}, #{by}, #{at}) "
            + "ON DUPLICATE KEY UPDATE price = #{price}, updated_by = #{by}, updated_at = #{at}")
    void upsert(@Param("ruleId") long ruleId, @Param("specId") long specId, @Param("date") LocalDate date,
            @Param("price") BigDecimal price, @Param("by") Long by, @Param("at") LocalDateTime at);

    /** 改回跟随基准价。 */
    @Delete("DELETE FROM rule_price WHERE price_date = #{date} AND spec_id = #{specId} AND rule_id = #{ruleId}")
    void delete(@Param("ruleId") long ruleId, @Param("specId") long specId, @Param("date") LocalDate date);

    /** 没为这个规格单独改过为 null。 */
    @Select("SELECT price FROM rule_price WHERE price_date = #{date} AND spec_id = #{specId} AND rule_id = #{ruleId}")
    BigDecimal price(@Param("ruleId") long ruleId, @Param("specId") long specId, @Param("date") LocalDate date);

    @Select("SELECT rule_id, spec_id, price_date, price, updated_by, updated_at FROM rule_price WHERE price_date = #{date}")
    List<RulePrice> onDate(@Param("date") LocalDate date);
}
