package cn.zhishi.account;

import static cn.zhishi.common.ApiSupport.forbidden;
import static cn.zhishi.core.Api.bad;

public final class DisplayNames {
    public static final String SUPER = "超级管理员";

    private DisplayNames() {}

    public static String require(String name, String actorRole) {
        if (SUPER.equals(name) && !"ADMIN".equals(actorRole)) throw bad("该昵称为系统保留");
        if ("ADMIN".equals(actorRole) && !SUPER.equals(name)) throw forbidden("超级管理员昵称不可修改");
        return name;
    }
}
