package com.egg.auth;

import java.security.SecureRandom;

/**
 * 给别人定的账号密码（多租户方案 9.3）：租户管理员定磅秤员的、平台管理员定租户管理员的，同一条规则、同一句原话、同一种生成值。
 * 用法：{@code @Size(min = MIN, max = MAX, message = LENGTH_RULE) @Pattern(regexp = TYPABLE, message = TYPABLE_RULE)}。
 * 不合成一个注解：接口文档（springdoc）不展开合成注解，密码的长度与字符规则会从 api/openapi.json 里消失。
 */
public final class AccountPassword {

    public static final int MIN = 6;
    public static final int MAX = 20;
    public static final String LENGTH_RULE = "密码要 6 至 20 位";
    /**
     * 管理员要把密码念给对方、对方在手机上照着输：只允许可见的 ASCII 字符（字母、数字、英文符号）和中间的空格。
     * 全角空格、不换行空格、零宽字符、控制字符在“只显示一次”的密码里看不出来；首尾空格同理；全是空格的过不了登录的 @NotBlank。
     * 空串留给 @Size 报。
     */
    public static final String TYPABLE = "(?!\\x20)[\\x20-\\x7E]*(?<!\\x20)";
    public static final String TYPABLE_RULE = "密码只能用字母、数字和英文符号，空格只能在中间";

    private static final SecureRandom RANDOM = new SecureRandom();

    private AccountPassword() {
    }

    /** 没定时生成 6 位数字（100000–999999）：对方在手机上输，原型也是这个长度。Web 密码框预填同样的规则。 */
    public static String orGenerated(String password) {
        return password != null ? password : String.valueOf(100000 + RANDOM.nextInt(900000));
    }
}
