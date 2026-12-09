package com.egg.platform;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.TableName;

/** 收蛋公司（多租户方案 4.1）。tenant 表不分公司，多租户插件不给它加条件。 */
@TableName("tenant")
public class Tenant {

    public Long id;
    public String name;
    public Boolean enabled;
    /** 最后改动它的平台管理员 id。 */
    public Long updatedBy;
    public LocalDateTime updatedAt;
}
