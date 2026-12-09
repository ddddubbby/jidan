package com.egg.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import com.egg.ScratchDb;
import com.egg.auth.AuthService.Client;
import com.egg.common.Role;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * 连库的多租户测试共用：整套后端（真的登录拦截器、多租户插件、Flyway 迁移、模拟好生意）接到一个专用的空库上，
 * 用 MockMvc 像客户端一样调接口。子类共用一个 Spring 上下文、也就共用这个库，所以每个测试自己建公司和账号，
 * 名称、手机号带随机数，不依赖别的测试留下的数据。
 *
 * <p>所有连库测试（不只本类的子类）都守这几条：
 * <ul>
 * <li>环境变量 EGG_TEST_DB_URL 给一个 JDBC 地址，账号密码写在地址参数里，例如
 * {@code jdbc:mysql://127.0.0.1:13306/eggtest?user=root&characterEncoding=utf8&connectionTimeZone=Asia/Shanghai}。
 * 没设就跳过：各测试类自己标 {@code @EnabledIfEnvironmentVariable}（这个注解不从父类继承）。</li>
 * <li>只借这个地址的服务器与账号：库一律经 {@link ScratchDb#create()} 新建一个随机名的空库，在里面迁移、写数据，
 * JVM 退出时删掉。地址里写的那个库没有测试写它（只有 {@link TargetDbUntouchedTest} 读行数，核对没被改），
 * 指向真实的库也不会被改动。所以这个账号要有建库、删库的权限，地址里的库要存在，空库就行。</li>
 * </ul>
 */
@SpringBootTest(properties = {"egg.chanjet.mode=fake", "egg.chanjet.base-url=http://127.0.0.1:9",
        "egg.seed-demo=false", "egg.admin.phone="})
@AutoConfigureMockMvc
@Import(TenantDbTest.TestDb.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class TenantDbTest {

    @TestConfiguration
    static class TestDb {
        @Bean
        DataSource dataSource() {
            return DataSourceBuilder.create().url(ScratchDb.create()).build();
        }
    }

    static final String PASSWORD = "test-pass-1234";
    /** 强度 4：只为测试跑得快，登录校验按哈希里记的强度算。 */
    static final BCryptPasswordEncoder BCRYPT = new BCryptPasswordEncoder(4);

    final ObjectMapper json = new ObjectMapper();

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    record Res(int status, JsonNode body) {
        String code() {
            return body.path("code").asText();
        }

        String message() {
            return body.path("message").asText();
        }
    }

    long newTenant(String label) {
        return insert("INSERT INTO tenant (name) VALUES (?)", label + ThreadLocalRandom.current().nextInt(1_000_000));
    }

    void setTenantEnabled(long tenant, boolean enabled) {
        jdbc.update("UPDATE tenant SET enabled = ? WHERE id = ?", enabled, tenant);
    }

    static String newPhone() {
        return "199" + ThreadLocalRandom.current().nextInt(10_000_000, 100_000_000);
    }

    long newAccount(long tenant, Role role, String phone, boolean enabled) {
        return insert("INSERT INTO account (tenant_id, name, phone, password_hash, role, enabled) VALUES (?, ?, ?, ?, ?, ?)",
                tenant, "测试" + role, phone, BCRYPT.encode(PASSWORD), role.name(), enabled);
    }

    /** 这家公司新开一个管理员，返回 Web 登录的 token。 */
    String admin(long tenant) throws Exception {
        String phone = newPhone();
        newAccount(tenant, Role.ADMIN, phone, true);
        return token(phone, Client.WEB);
    }

    /** 第 round 轮要发的请求。 */
    interface Round {
        Res send(int round) throws Exception;
    }

    /** 两家同时发请求：每轮两边各发一个、一起出发，连发 rounds 轮，返回两边的全部答复。 */
    static List<Res> bothAtOnce(int rounds, Round a, Round b) throws Exception {
        CyclicBarrier together = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<List<Res>>> runs = new ArrayList<>();
            for (Round side : List.of(a, b)) {
                runs.add(pool.submit(() -> {
                    List<Res> out = new ArrayList<>();
                    for (int i = 0; i < rounds; i++) {
                        together.await(30, TimeUnit.SECONDS);
                        out.add(side.send(i));
                    }
                    return out;
                }));
            }
            List<Res> all = new ArrayList<>();
            for (Future<List<Res>> run : runs) {
                all.addAll(run.get());
            }
            return all;
        } finally {
            pool.shutdownNow();
        }
    }

    Res login(String phone, String password, Client client) throws Exception {
        return post("/api/auth/login", null, new LoginBody(phone, password, client.name()));
    }

    record LoginBody(String phone, String password, String client) {
    }

    String token(String phone, Client client) throws Exception {
        return ok(login(phone, PASSWORD, client)).path("token").asText();
    }

    Res get(String path, String token) throws Exception {
        return send(MockMvcRequestBuilders.get(URI.create(path)), token, null);
    }

    Res post(String path, String token, Object body) throws Exception {
        return send(MockMvcRequestBuilders.post(URI.create(path)), token, body);
    }

    Res put(String path, String token, Object body) throws Exception {
        return send(MockMvcRequestBuilders.put(URI.create(path)), token, body);
    }

    static JsonNode ok(Res r) {
        assertThat(r.status()).as("%s", r.body()).isEqualTo(200);
        return r.body();
    }

    private Res send(MockHttpServletRequestBuilder req, String token, Object body) throws Exception {
        if (token != null) {
            req.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        MockHttpServletResponse res = mvc.perform(req).andReturn().getResponse();
        String text = res.getContentAsString(StandardCharsets.UTF_8);
        return new Res(res.getStatus(), text.isEmpty() ? json.nullNode() : json.readTree(text));
    }

    private long insert(String sql, Object... args) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }
}
