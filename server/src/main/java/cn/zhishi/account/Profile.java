package cn.zhishi.account;

import cn.zhishi.common.Store;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static cn.zhishi.account.AuthController.current;
import static cn.zhishi.core.Api.str;
import static cn.zhishi.core.Api.uuid;

@RestController
@RequestMapping("/api/v1")
public class Profile {
    private final Store db;
    private final AuthService auth;
    public Profile(Store db,AuthService auth) { this.db=db; this.auth=auth; }

    @GetMapping("/profile")
    public Map<String,Object> get() {
        var data=new LinkedHashMap<>(auth.me(current().id()));
        data.put("name",data.get("displayName"));
        data.put("username",data.get("account"));
        return data;
    }

    @PutMapping("/profile")
    @Transactional
    public Map<String,Object> update(@RequestBody Map<String,Object> input) {
        String field=input.containsKey("displayName")?"displayName":"name";
        String name=str(input,field,80,true);
        if ("SUPER_ADMIN".equals(current().role()) && !"超级管理员".equals(name))
            throw cn.zhishi.common.ApiSupport.forbidden("超级管理员昵称不可修改");
        db.run("UPDATE app_user SET display_name=? WHERE id=?",name,current().id());
        return get();
    }

    @PutMapping("/auth/password")
    public Map<String,Object> password(@RequestBody Map<String,Object> input) {
        return auth.changePassword(current().id(),input);
    }
}

@Component
@Order(2)
class DemoAdministrator implements ApplicationRunner {
    private final Store db;
    private final PasswordEncoder encoder;
    private final String account;
    private final String password;

    DemoAdministrator(Store db,PasswordEncoder encoder,@Value("${app.demo-admin-account:}") String account,
                      @Value("${app.demo-admin-password:}") String password) {
        this.db=db; this.encoder=encoder; this.account=account; this.password=password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (account.isBlank() && password.isBlank()) return;
        if (account.isBlank() || password.length()<8 || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72)
            throw new IllegalStateException("Invalid explicit demo administrator configuration");
        if (db.find("SELECT id FROM app_user WHERE role IN ('ADMIN','SUPER_ADMIN') LIMIT 1").isPresent()) return;
        if (db.find("SELECT id FROM app_user WHERE account_norm=?",Tokens.accountNorm(account)).isPresent())
            throw new IllegalStateException("Administrator account is already used by another role");
        String adminId=uuid();
        db.run("INSERT INTO app_user(id,account_norm,display_name,password_hash,role) VALUES(?,?,?,?,'ADMIN')",
            adminId,Tokens.accountNorm(account),"超级管理员",encoder.encode(password));
        // 演示/CI 环境语义：演示管理员自动分配到全部 ACTIVE 班级，对齐 V14 迁移对存量管理员的回填。
        // 仅在配置了 DEMO_ADMIN_* 时生效；生产不配置这些变量，"未分配管理员不可见任何班级"的产品约束不受影响。
        db.run("INSERT IGNORE INTO admin_class(admin_id,class_id) SELECT ?,id FROM school_class WHERE status='ACTIVE'",adminId);
    }
}
