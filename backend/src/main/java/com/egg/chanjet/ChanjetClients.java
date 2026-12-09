package com.egg.chanjet;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import com.egg.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 当前公司的好生意客户端（多租户方案 7.1）。每次都按 {@link TenantChanjetSettings} 读这家的设置，选实现：
 * fake 是 {@link FakeChanjetClient}，real 是 {@link RealChanjetClient}。real 缺哪几项不影响启动，同步与回传时报出来。
 * <p>
 * 设置与上次一字不差时沿用同一个客户端对象，只为留住它内存里的状态：模拟好生意的回传记录、流水号与失败开关，
 * certificate 方式换来的 openToken。设置一改，下一次调用就换新的。每家一个，互不共用。
 */
@Component
public class ChanjetClients {

    /** 回传事务会跨过这次调用，超时 15 秒（开发规格 3.4）。 */
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private final TenantChanjetSettings settings;
    private final String baseUrl;
    private final ObjectMapper json;
    private final AuthStore store;
    private final Map<Long, ChanjetClient> clients = new ConcurrentHashMap<>();

    public ChanjetClients(TenantChanjetSettings settings,
            @Value("${egg.chanjet.base-url:https://openapi.chanjet.com}") String baseUrl, ObjectMapper json,
            AuthStore store) {
        this.settings = settings;
        this.baseUrl = baseUrl;
        this.json = json;
        this.store = store;
    }

    /** 当前公司（{@link TenantContext}）的客户端；不在某家公司的上下文里时抛 {@link TenantContext.Missing}。 */
    public ChanjetClient current() {
        long tenant = TenantContext.current();
        ChanjetSettings row = settings.row(tenant);
        ChanjetSettings cfg = settings.effective(tenant, row);
        return clients.compute(tenant, (id, old) -> switch (cfg.mode()) {
            case FAKE -> old instanceof FakeChanjetClient f && Objects.equals(f.bookId(), row.bookId()) ? old
                    : new FakeChanjetClient(row.bookId());
            case REAL -> old instanceof RealChanjetClient r && r.settings().equals(cfg) ? old
                    : new RealChanjetClient(cfg, baseUrl, TIMEOUT, id == TenantContext.DEFAULT_TENANT, json, store);
        });
    }
}
