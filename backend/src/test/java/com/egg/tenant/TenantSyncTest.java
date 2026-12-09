package com.egg.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.egg.auth.AuthService.Client;
import com.egg.common.Role;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 两家公司的管理员同时点“同步档案”，两边都成功，档案各归各家（多租户方案 5.6、MT-2 验收）。
 * 两家从模拟好生意拉到的是同一套编码，写进同几张共用的档案表。
 */
@EnabledIfEnvironmentVariable(named = "EGG_TEST_DB_URL", matches = ".+")
class TenantSyncTest extends TenantDbTest {

    static final int ROUNDS = 20;

    @Test
    void 两家同时同步档案都成功_档案各归各家() throws Exception {
        long a = newTenant("同步A");
        long b = newTenant("同步B");
        String adminA = admin(a);
        String adminB = admin(b);

        CyclicBarrier together = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<List<Res>>> runs = new ArrayList<>();
        try {
            for (String admin : List.of(adminA, adminB)) {
                runs.add(pool.submit(() -> {
                    List<Res> out = new ArrayList<>();
                    for (int i = 0; i < ROUNDS; i++) {
                        together.await(30, TimeUnit.SECONDS);
                        out.add(post("/api/archive/sync", admin, null));
                    }
                    return out;
                }));
            }
            List<Res> all = new ArrayList<>();
            for (Future<List<Res>> run : runs) {
                all.addAll(run.get());
            }
            assertThat(all).hasSize(2 * ROUNDS).allSatisfy(r -> assertThat(r.status()).as("%s", r.body()).isEqualTo(200));
        } finally {
            pool.shutdownNow();
        }

        for (long tenant : List.of(a, b)) {
            assertThat(countByTable(tenant)).as("公司 %d 的档案条数与模拟好生意一致，不多不少", tenant)
                    .isEqualTo(Map.of("product", 2L, "vendor", 4L, "vendor_phone", 5L, "customer", 2L, "warehouse", 2L));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM vendor_phone p JOIN vendor v ON v.id = p.vendor_id"
                + " WHERE p.tenant_id IN (?, ?) AND p.tenant_id <> v.tenant_id", Long.class, a, b))
                .as("号码挂在本家的农户上").isZero();
    }

    String admin(long tenant) throws Exception {
        String phone = newPhone();
        newAccount(tenant, Role.ADMIN, phone, true);
        return token(phone, Client.WEB);
    }

    Map<String, Long> countByTable(long tenant) {
        Map<String, Long> counts = new HashMap<>();
        for (String table : List.of("product", "vendor", "vendor_phone", "customer", "warehouse")) {
            counts.put(table, jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE tenant_id = ?", Long.class,
                    tenant));
        }
        return counts;
    }
}
