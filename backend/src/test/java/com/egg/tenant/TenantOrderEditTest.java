package com.egg.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 两家公司的管理员同时改各自的待审核单，两边都成功，箱各归各单（多租户方案 5.6）。
 * 单据 id 各家共用一套自增号，两家的单在逐箱流水的 (order_id, seq) 索引上挨着。
 */
@EnabledIfEnvironmentVariable(named = "EGG_TEST_DB_URL", matches = ".+")
class TenantOrderEditTest extends TenantDbTest {

    static final int ROUNDS = 20;
    static final String TODAY = LocalDate.now().toString();

    /** 一家公司的管理员和建单要用的档案、规则。 */
    record Company(String admin, long vendor, long rule, long warehouse) {
    }

    @Test
    void 两家同时改相邻的待审核单都成功_箱各归各单() throws Exception {
        Company a = company("改单A");
        Company b = company("改单B");
        long orderA = submit(a, List.of(1, 2, 3));
        long orderB = submit(b, List.of(2, 3));
        assertThat(orderB).as("B 的单紧跟在 A 的单后面").isEqualTo(orderA + 1);

        // A 每轮原样保存；B 在“删掉 1 号箱”和“加回 1 号箱”之间来回改，加回的箱号比这张单现有的都小
        List<Res> all = bothAtOnce(ROUNDS, i -> edit(a, orderA, List.of(1, 2, 3)),
                i -> edit(b, orderB, i % 2 == 0 ? List.of(1, 2, 3) : List.of(2, 3)));
        assertThat(all).extracting(Res::status).as("两家各改 %d 次的状态码", ROUNDS).hasSize(2 * ROUNDS).containsOnly(200);

        assertThat(seqs(a, orderA)).isEqualTo(List.of(1, 2, 3));
        assertThat(seqs(b, orderB)).isEqualTo((ROUNDS - 1) % 2 == 0 ? List.of(1, 2, 3) : List.of(2, 3));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM weigh_record r JOIN purchase_order o ON o.id = r.order_id"
                + " WHERE r.order_id IN (?, ?) AND r.tenant_id <> o.tenant_id", Long.class, orderA, orderB))
                .as("箱记在本家的单上").isZero();
    }

    Company company(String label) throws Exception {
        String admin = admin(newTenant(label));
        ok(post("/api/archive/sync", admin, null));
        long product = firstId(admin, "/api/archive/products");
        long spec = ok(post("/api/specs", admin, Map.of("name", "360枚/箱", "eggCount", 360, "stdNetJin", 90)))
                .path("id").asLong();
        long tare = ok(post("/api/tares", admin, Map.of("name", "2号包装箱", "tareJin", 4, "hotkey", true)))
                .path("id").asLong();
        ok(put("/api/base-prices", admin, Map.of("date", TODAY, "specId", spec, "price", 180)));
        long rule = ok(post("/api/rules", admin, Map.of("name", "粉蛋收购方案", "kind", "BUY", "productId", product,
                "specId", spec, "tareBoxId", tare, "coef", 0.5))).path("id").asLong();
        return new Company(admin, firstId(admin, "/api/archive/vendors"), rule,
                firstId(admin, "/api/archive/warehouses"));
    }

    long submit(Company c, List<Integer> seqs) throws Exception {
        String batchNo = ok(post("/api/batches", c.admin(), null)).path("batchNo").asText();
        return ok(post("/api/orders", c.admin(), Map.of("batchNo", batchNo, "vendorId", c.vendor(), "ruleId", c.rule(),
                "warehouseId", c.warehouse(), "boxes", boxes(seqs)))).path("id").asLong();
    }

    Res edit(Company c, long order, List<Integer> seqs) throws Exception {
        return put("/api/orders/" + order, c.admin(), Map.of("bizDate", TODAY, "vendorId", c.vendor(), "ruleId", c.rule(),
                "warehouseId", c.warehouse(), "boxes", boxes(seqs)));
    }

    List<Integer> seqs(Company c, long order) throws Exception {
        List<Integer> out = new ArrayList<>();
        ok(get("/api/orders/" + order + "/records", c.admin())).path("boxes").forEach(box -> out.add(box.path("seq").asInt()));
        out.sort(null);
        return out;
    }

    static List<Map<String, Object>> boxes(List<Integer> seqs) {
        return seqs.stream().<Map<String, Object>>map(s -> Map.of("seq", s, "netJin", 90 + s)).toList();
    }

    long firstId(String admin, String path) throws Exception {
        JsonNode items = ok(get(path, admin)).path("items");
        assertThat(items).as("%s 不是空的", path).isNotEmpty();
        return items.get(0).path("id").asLong();
    }
}
