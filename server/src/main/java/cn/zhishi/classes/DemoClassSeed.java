package cn.zhishi.classes;

import cn.zhishi.account.Tokens;
import cn.zhishi.common.Store;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class DemoClassSeed {
    @Bean
    ApplicationRunner seedDemoClass(Store db,
                                    @Value("${app.demo-join-code:}") String joinCode) {
        return args -> {
            if (joinCode.isBlank()) return;
            String hash = Tokens.sha256(joinCode.strip());
            if (db.find("SELECT id FROM school_class WHERE class_code_hash=?", hash).isPresent()) return;
            db.run("INSERT INTO school_class(id,name,class_code_hash,join_policy,status) VALUES(?,?,?,'OPEN','ACTIVE')",
                UUID.randomUUID().toString(), "软件工程演示班", hash);
        };
    }
}
