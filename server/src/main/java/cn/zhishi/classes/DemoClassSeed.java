package cn.zhishi.classes;

import cn.zhishi.account.Tokens;
import cn.zhishi.common.Store;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;

@Configuration
public class DemoClassSeed {
    @Bean
    @Order(1)
    ApplicationRunner seedDemoClass(Store db,
                                    @Value("${app.demo-join-code:}") String joinCode) {
        return args -> {
            if (joinCode.isBlank()) return;
            String code = joinCode.strip();
            String hash = Tokens.sha256(code);
            // 按班级名定位演示班并同步入班码：迁移重置过哈希时也能自动修复，避免重复建班
            var existing = db.find("SELECT id FROM school_class WHERE name='软件工程演示班' LIMIT 1");
            if (existing.isPresent()) {
                db.run("UPDATE school_class SET class_code_hash=?, join_code=? WHERE id=?",
                    hash, code, existing.get().get("id"));
                return;
            }
            db.run("INSERT INTO school_class(id,name,class_code_hash,join_code,join_policy,status) VALUES(?,?,?,?, 'OPEN','ACTIVE')",
                UUID.randomUUID().toString(), "软件工程演示班", hash, code);
        };
    }
}
