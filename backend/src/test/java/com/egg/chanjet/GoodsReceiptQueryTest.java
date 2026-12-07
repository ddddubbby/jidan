package com.egg.chanjet;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 读回进货单：照文档“进货单查询”的地址与响应示例形状（goodsItems[].transQty/transUom/trans2Qty/trans2Uom）。未经真实账套验证。 */
class GoodsReceiptQueryTest {

    HttpServer server;

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void getsByIdAndParsesBothUnits() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            seen.set(ex.getRequestMethod() + " " + ex.getRequestURI() + " token=" + ex.getRequestHeaders().getFirst("openToken"));
            byte[] b = ("{\"success\":true,\"code\":\"openapi.e0000\",\"data\":{\"id\":975865062883328,\"goodsItems\":["
                    + "{\"transQty\":6,\"transUom\":\"箱\",\"trans2Qty\":89.76,\"trans2Uom\":\"斤\",\"hierarchyPkgQtysText\":\"6箱\"}]}}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream o = ex.getResponseBody()) {
                o.write(b);
            }
        });
        server.start();
        RealChanjetClient c = new RealChanjetClient(new RealChanjetClient.Settings(
                "http://127.0.0.1:" + server.getAddress().getPort(), "k", "s", "BOOK", "tok", null, null,
                RealChanjetClient.TokenMode.STATIC, Duration.ofSeconds(5)), new ObjectMapper());

        ChanjetClient.LineQty q = c.queryGoodsReceipt("975865062883328");

        assertThat(seen.get()).isEqualTo("GET /accounting/openapi/cc/goodsreceipt/query/975865062883328/BOOK token=tok");
        assertThat(q.qty()).isEqualByComparingTo("6");
        assertThat(q.uom()).isEqualTo("箱");
        assertThat(q.qty2()).isEqualByComparingTo("89.76");
        assertThat(q.uom2()).isEqualTo("斤");
    }
}
