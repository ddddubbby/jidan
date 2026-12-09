package com.egg.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.concurrent.ThreadLocalRandom;

import javax.sql.DataSource;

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
 * 连库的多租户测试共用：整套后端（真的登录拦截器、多租户插件、Flyway 迁移、模拟好生意）接到环境变量
 * EGG_TEST_DB_URL 指的库上（JDBC 地址，账号密码写在地址参数里），用 MockMvc 像客户端一样调接口。
 * 子类自己标 {@code @EnabledIfEnvironmentVariable}（这个注解不从父类继承），没设就整个跳过。
 * 每个测试自己建公司和账号，名称、手机号带随机数，不依赖库里原有的数据。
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
            return DataSourceBuilder.create().url(System.getenv("EGG_TEST_DB_URL")).build();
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
