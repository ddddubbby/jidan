package com.egg.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 两家公司的管理员同时保存系统设置、高级选项，两边都成功，各存各的（多租户方案 5.6）。
 * 一次保存改几项，从第二轮起这几项都已有值，保存是覆盖。
 */
@EnabledIfEnvironmentVariable(named = "EGG_TEST_DB_URL", matches = ".+")
class TenantOptionsTest extends TenantDbTest {

    static final int ROUNDS = 20;

    /** 系统设置页的几项，在两组值之间来回改。 */
    static final List<Map<String, String>> SETTINGS = List.of(
            Map.of("round.mode", "floor", "invoice.tax-rate", "13", "label.width-mm", "50", "weigh.empty-below-jin", "8"),
            Map.of("round.mode", "ceil", "invoice.tax-rate", "9", "label.width-mm", "55", "weigh.empty-below-jin", "7"));

    /** 高级选项页的几项。 */
    static final List<Map<String, String>> OPTIONS = List.of(
            Map.of("print.dpi", "300", "scale.stable-window-ms", "800", "print.offset-x-mm", "1"),
            Map.of("print.dpi", "203", "scale.stable-window-ms", "600", "print.offset-x-mm", "2"));

    @Test
    void 两家同时保存系统设置都成功_各存各的() throws Exception {
        bothSaveAtOnce("/api/settings", SETTINGS);
    }

    @Test
    void 两家同时保存高级选项都成功_各存各的() throws Exception {
        bothSaveAtOnce("/api/options", OPTIONS);
    }

    /** A 第 i 轮存第 i 组值，B 存另一组；最后一轮两家存的不一样，各自读回自己的。 */
    void bothSaveAtOnce(String path, List<Map<String, String>> variants) throws Exception {
        long a = newTenant("设置A");
        long b = newTenant("设置B");
        String adminA = admin(a);
        String adminB = admin(b);

        List<Res> all = bothAtOnce(ROUNDS, i -> put(path, adminA, new Form(variants.get(i % 2))),
                i -> put(path, adminB, new Form(variants.get((i + 1) % 2))));
        assertThat(all).extracting(Res::status).as("两家各保存 %d 次的状态码", ROUNDS).hasSize(2 * ROUNDS).containsOnly(200);

        assertThat(values(get(path, adminA), variants.get(0).keySet())).isEqualTo(variants.get((ROUNDS - 1) % 2));
        assertThat(values(get(path, adminB), variants.get(0).keySet())).isEqualTo(variants.get(ROUNDS % 2));
        for (long tenant : List.of(a, b)) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM `option` WHERE tenant_id = ?", Long.class, tenant))
                    .as("公司 %d 每项一行", tenant).isEqualTo((long) variants.get(0).size());
        }
    }

    record Form(Map<String, String> values) {
    }

    static Map<String, String> values(Res page, Set<String> keys) {
        Map<String, String> out = new HashMap<>();
        for (JsonNode item : ok(page).path("items")) {
            if (keys.contains(item.path("key").asText())) {
                out.put(item.path("key").asText(), item.path("value").asText());
            }
        }
        return out;
    }
}
