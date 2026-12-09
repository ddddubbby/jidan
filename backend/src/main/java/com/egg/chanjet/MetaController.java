package com.egg.chanjet;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MetaController {

    /** @param chanjetMode fake / real；Web 据此显示“演示模式” */
    public record Meta(String chanjetMode, String bookName) {
    }

    private final ChanjetClients chanjet;

    public MetaController(ChanjetClients chanjet) {
        this.chanjet = chanjet;
    }

    /** 当前登录人所在公司的好生意模式与账套名（多租户方案 7.1）。 */
    @GetMapping("/api/meta")
    public Meta meta() {
        ChanjetClient hs = chanjet.current();
        return new Meta(hs instanceof RealChanjetClient ? "real" : "fake", hs.bookName());
    }
}
