package com.jidan.receiving.data

import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.POST
import retrofit2.http.Query

/**
 * Retrofit 接口表（开发规格 5.2）。这里只放磅秤员账号能调的接口；商品、规格、仓库都走 bootstrap，
 * 不得直连仅管理员的档案接口。后来放开给磅秤员的，后端各有测试核对：基准价 `ScaleBasePriceTest`（FB-1），
 * 规则行情价与包装箱列表 `ScaleRuleEditTest`（FB-4）。
 */
interface EggApi {
    @POST("api/auth/login")
    suspend fun login(@Body body: LoginRequest): LoginResult

    @GET("api/auth/me")
    suspend fun me(): CurrentUser

    @GET("api/app/version")
    suspend fun appVersion(): AppVersion

    @GET("api/app/bootstrap")
    suspend fun bootstrap(): BootstrapResponse

    @GET("api/farmers")
    suspend fun farmersByTail(@Query("tail") tail: String?): List<FarmerDto>

    /** 按名称、编码、号码或拼音首字母找农户（好生意里没填号码的农户靠这个）。 */
    @GET("api/farmers")
    suspend fun farmersByName(@Query("q") q: String): List<FarmerDto>

    @GET("api/farmers/recent")
    suspend fun farmersRecent(): List<FarmerDto>

    @POST("api/batches")
    suspend fun createBatch(@Body body: BatchRequest = BatchRequest()): BatchDto

    @POST("api/orders/quote")
    suspend fun quote(@Body body: QuoteRequest): QuoteResult

    @POST("api/orders")
    suspend fun submit(@Body body: SubmitRequest): SubmittedDto

    @GET("api/rules")
    suspend fun rules(
        @Query("kind") kind: String? = null,
        @Query("productId") productId: Long? = null,
        @Query("specId") specId: Long? = null,
        @Query("enabled") enabled: Boolean? = null,
        @Query("q") q: String? = null,
    ): List<RuleViewDto>

    @PUT("api/rules/{id}")
    suspend fun updateRule(@Path("id") id: Long, @Body body: RulePatch): RuleViewDto

    /** 单独改规则今日的行情价（FB-4）；同规格基准价一保存就复位（0.2.2-1.2）。 */
    @PUT("api/rules/{id}/price")
    suspend fun setRulePrice(@Path("id") id: Long, @Body body: RulePriceRequest): RuleDayPriceDto

    /** 包装箱，含停用的（FB-4 规则弹层换包装箱）。 */
    @GET("api/tares")
    suspend fun tares(): List<TareBoxDto>

    /** 改某日某规格的基准价（FB-1）。同规格规则这一天单独改过的行情价由后端复位（0.2.2-1.2）。 */
    @PUT("api/base-prices")
    suspend fun saveBasePrice(@Body body: BasePriceRequest): BasePriceItem
}
