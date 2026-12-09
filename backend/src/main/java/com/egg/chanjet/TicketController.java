package com.egg.chanjet;

import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import com.egg.chanjet.TenantChanjetSettings.PushKeys;
import com.egg.common.Access;
import com.egg.common.Access.Who;
import com.egg.common.ApiException;
import com.egg.tenant.TenantContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Token 安全级别“高”（附录 E P8-5）：
 * <ul>
 * <li>{@code POST /api/chanjet/ticket}：开放平台的消息接收地址，各家公司共用这一个（多租户方案 7.2）。不用登录。
 * 报文里的 appKey 在密文里，先拿各家公司不重复的消息加解密密钥逐个试（1 号公司没填时用 CHANJET_ENCRYPT_KEY），
 * 能解开的才当作开放平台发来的；再把 {@code APP_TICKET} 写给消息加解密密钥就是解开它的那一把、且 appKey 与它相同的每一家
 * （1 号公司没填时用 CHANJET_APP_KEY），各家一行、覆盖保存。只看 appKey 的话，知道别家密钥的人能替这家写入假 appTicket。
 * 其他消息类型（含连通测试 {@code APP_TEST}）只记日志。报文格式见 {@link TicketProtocol}（待核对）。
 * 分发的写法是推测的，未经实物验证，要在 H-3 用真实账套核对。</li>
 * <li>{@code GET /api/chanjet/status}：给 Web 显示当前公司的“appTicket 最近收到”与能不能同步。</li>
 * </ul>
 */
@RestController
public class TicketController {

    private static final Logger log = LoggerFactory.getLogger(TicketController.class);

    /**
     * @param tokenMode   fake（模拟好生意）/ ticket / certificate / static
     * @param ticketAt    最近一次收到 appTicket 的时间；没收到过为空（只在 ticket 方式下有）
     * @param ticketFresh 最近的 appTicket 还没过期
     * @param tokenUntil  库里的 openToken 用到什么时候；没有为空（只在 ticket 方式下有）
     * @param ready       现在能不能向好生意发请求；ticket 方式下要么有没到期的 token，要么有没过期的 appTicket
     */
    public record ChanjetStatus(String tokenMode, Instant ticketAt, boolean ticketFresh, Instant tokenUntil, boolean ready) {
    }

    private final ChanjetClients chanjet;
    private final TenantChanjetSettings settings;
    private final AuthStore store;
    private final ObjectMapper json;
    private final Clock clock = Clock.systemUTC();

    public TicketController(ChanjetClients chanjet, TenantChanjetSettings settings, AuthStore store,
            ObjectMapper json) {
        this.chanjet = chanjet;
        this.settings = settings;
        this.store = store;
        this.json = json;
    }

    @Access(Who.PUBLIC)
    @PostMapping(value = "/api/chanjet/ticket", produces = MediaType.APPLICATION_JSON_VALUE)
    public String receiveTicket(@RequestBody(required = false) String body) {
        List<PushKeys> companies = settings.pushKeys();
        List<String> keys = companies.stream().map(PushKeys::encryptKey).filter(Objects::nonNull).distinct().toList();
        if (keys.isEmpty()) {
            log.warn("好生意推送 收到一条消息，但哪家公司都没有配置消息加解密密钥（CHANJET_ENCRYPT_KEY），解不开");
            throw ApiException.invalid("没有配置 CHANJET_ENCRYPT_KEY");
        }
        Opened opened = decrypt(body, keys);
        if (opened == null) {
            log.warn("好生意推送 {} 个密钥都解不开；原文前 200 字 {}", keys.size(), abbreviate(body));
            throw ApiException.invalid("消息解不开，核对 CHANJET_ENCRYPT_KEY 与开放平台的消息加解密密钥是否一致");
        }
        JsonNode msg = opened.msg();
        String type = msg.path(TicketProtocol.FIELD_MSG_TYPE).asText("");
        String from = msg.path(TicketProtocol.FIELD_APP_KEY).asText("");
        List<Long> to = companies.stream().filter(c -> opened.key().equals(c.encryptKey()) && from.equals(c.appKey()))
                .map(PushKeys::tenantId).toList();
        if (to.isEmpty()) {
            log.warn("好生意推送 {} 来自 appKey={}，没有哪家公司的 appKey 与它相同、消息加解密密钥又正是解开它的这一把，不处理", type,
                    RealChanjetClient.mask(from));
            return TicketProtocol.REPLY_OK;
        }
        if (TicketProtocol.MSG_APP_TICKET.equals(type)) {
            String ticket = msg.path(TicketProtocol.FIELD_BIZ_CONTENT).path(TicketProtocol.FIELD_APP_TICKET).asText("");
            if (ticket.isBlank()) {
                log.warn("好生意推送 APP_TICKET 里没有 appTicket，不处理");
                return TicketProtocol.REPLY_OK;
            }
            Instant at = clock.instant();
            to.forEach(tenant -> TenantContext.run(tenant, () -> store.saveTicket(from, ticket, at)));
            log.info("好生意推送 收到 appTicket={}，写给公司 {}", RealChanjetClient.mask(ticket), to);
        } else {
            log.info("好生意推送 收到 {} 消息，只记日志", type.isBlank() ? "（无类型）" : type);
        }
        return TicketProtocol.REPLY_OK;
    }

    /** 解开的报文与解开它的那把密钥。 */
    private record Opened(String key, JsonNode msg) {
    }

    /** 逐把密钥试，解出来是 JSON 对象的才算解开；都不行返回 null。 */
    private Opened decrypt(String body, List<String> keys) {
        JsonNode cipher;
        try {
            JsonNode outer = json.readTree(body == null ? "" : body);
            cipher = outer == null ? null : outer.get(TicketProtocol.FIELD_ENCRYPT_MSG);
        } catch (JsonProcessingException e) {
            return null;
        }
        if (cipher == null || !cipher.isTextual()) {
            return null;
        }
        for (String key : keys) {
            try {
                JsonNode msg = json.readTree(TicketProtocol.decrypt(cipher.asText(), key));
                if (msg != null && msg.isObject()) {
                    return new Opened(key, msg);
                }
            } catch (GeneralSecurityException | IllegalArgumentException | JsonProcessingException e) {
                // 不是这一把，试下一把
            }
        }
        return null;
    }

    @Access(Who.ADMIN)
    @GetMapping("/api/chanjet/status")
    public ChanjetStatus chanjetStatus() {
        if (!(chanjet.current() instanceof RealChanjetClient real)) {
            return new ChanjetStatus("fake", null, false, null, true);
        }
        RealChanjetClient.TokenMode mode = real.mode();
        if (mode != RealChanjetClient.TokenMode.TICKET) {
            return new ChanjetStatus(mode.name().toLowerCase(java.util.Locale.ROOT), null, false, null, true);
        }
        Instant now = clock.instant();
        AuthStore.State s = store.load(real.settings().appKey());
        boolean fresh = s.appTicket() != null && s.ticketAt() != null
                && now.isBefore(s.ticketAt().plus(TicketProtocol.TICKET_TTL));
        boolean tokenOk = s.accessToken() != null && s.accessUntil() != null && now.isBefore(s.accessUntil());
        boolean refreshOk = s.refreshToken() != null && s.refreshUntil() != null && now.isBefore(s.refreshUntil());
        return new ChanjetStatus("ticket", s.ticketAt(), fresh, tokenOk ? s.accessUntil() : null, fresh || tokenOk || refreshOk);
    }

    private static String abbreviate(String s) {
        if (s == null) {
            return "";
        }
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }
}
