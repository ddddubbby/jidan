package com.jidan.receiving.data

import com.jidan.receiving.core.Jin
import com.jidan.receiving.core.Tare
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeParseException

/** [CatalogRepository.catalog] 的结果。 */
data class Catalog(
    val products: List<NamedDto>,
    val specs: List<SpecDto>,
    val warehouses: List<NamedDto>,
    val tares: List<TareDto>,
    /** 启用的收购规则，建单时按名称选 */
    val rules: List<RuleViewDto> = emptyList(),
    /** bootstrap 里没有 rules 字段：服务器还是 0.2.0 之前的后端 */
    val oldBackend: Boolean = false,
    /** 服务器当日（bootstrap 的 date）；基准价按它改，手机日期可能不是北京时间的当天 */
    val date: LocalDate? = null,
)

/**
 * 规则的 [RuleViewDto.basePrice] 以服务器给规则的为准：规格停用了不在 specs 里，只有规则带着它（FB-1）。
 * 规则没带的（演示版离线后端不给）按同规格的补上；两处都没有就是当日没录。
 */
fun BootstrapResponse.toCatalog(): Catalog {
    val specPrice = specs.orEmpty().associate { it.id to it.basePrice }
    return Catalog(
        products = products.orEmpty(),
        specs = specs.orEmpty(),
        warehouses = warehouses.orEmpty(),
        tares = tares.orEmpty(),
        rules = rules.orEmpty()
            .filter { it.enabled && (it.kind == null || it.kind.equals("BUY", ignoreCase = true)) }
            .map { r -> if (r.basePrice != null) r else r.copy(basePrice = specPrice[r.specId]) },
        oldBackend = rules == null,
        date = date?.let { d -> try { LocalDate.parse(d) } catch (_: DateTimeParseException) { null } },
    )
}

/** 规则引用的包装箱作皮重（取到规则那一刻包装箱的皮重）；改版前的规则没设包装箱时为空。 */
fun RuleViewDto.boxTare(): Tare? =
    if (tareName != null && tareJin != null) Tare(Jin.of(tareJin), tareName) else null

/** 建单用的档案与规则：商品、规格、仓库、皮重、启用的收购规则取自 bootstrap，农户与改规则走磅秤员可调的接口（开发规格 5.2）。 */
class CatalogRepository(
    private val client: ApiClient,
) {
    suspend fun farmersByTail(tail: String): List<FarmerDto> =
        client.runApi { this.farmersByTail(tail) }

    suspend fun farmersByName(q: String): List<FarmerDto> =
        client.runApi { this.farmersByName(q) }

    suspend fun farmersRecent(): List<FarmerDto> =
        client.runApi { this.farmersRecent() }

    /** 某商品规格下启用的收购规则（单据里换规则用：换了也不动已称的箱）。 */
    suspend fun buyRules(productId: Long, specId: Long): List<RuleViewDto> =
        client.runApi { this.rules(kind = "BUY", productId = productId, specId = specId, enabled = true) }
            .filter { it.enabled }

    /** 改规则的包装箱、每斤尾差、每箱损耗（为空的不改），交回服务器上改好的规则。 */
    suspend fun updateRule(ruleId: Long, patch: RulePatch): RuleViewDto =
        client.runApi { this.updateRule(ruleId, patch) }

    /**
     * 改规则今日的行情价（FB-4），[price] 为 null 改回跟随基准价。不带日期，服务器按它的当日；
     * 交回服务器存下的。失败时抛出 [ApiError]，带服务器的原话。
     */
    suspend fun setRulePrice(ruleId: Long, price: BigDecimal?): RuleDayPriceDto =
        client.runApi { this.setRulePrice(ruleId, RulePriceRequest(price)) }

    /** 启用的包装箱，规则弹层从这里选（FB-4）。 */
    suspend fun boxes(): List<TareBoxDto> =
        client.runApi { this.tares() }.filter { it.enabled }

    /** 改 [date] 这一天 [specId] 规格的基准价（FB-1），交回存上的价；失败时抛出 [ApiError]，带服务器的原话。 */
    suspend fun saveBasePrice(date: LocalDate, specId: Long, price: BigDecimal): BasePriceItem =
        client.runApi { this.saveBasePrice(BasePriceRequest(date.toString(), specId, price)) }

    /**
     * 商品、规格（含标准净含量与当日基准价）、仓库、热键皮重，一次从 bootstrap 取齐。
     * 磅秤员账号调不了档案、规格、皮重这些仅管理员的接口（开发规格 5.2）。
     */
    suspend fun catalog(): Catalog = client.runApi { this.bootstrap() }.toCatalog()

    /** 作热键的皮重（后端只下发这一类）。 */
    suspend fun tareHotkeys(): List<TareDto> = catalog().tares

    /** 取当日批次号；失败时抛出，由称重页显示错误。 */
    suspend fun nextBatchNo(): String =
        client.runApi { this.createBatch(BatchRequest()) }.batchNo
}
