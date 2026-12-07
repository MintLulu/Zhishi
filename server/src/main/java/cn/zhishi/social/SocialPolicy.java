package cn.zhishi.social;

import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;
import cn.zhishi.common.Store;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class SocialPolicy {
    private final Store db;
    public SocialPolicy(Store db) { this.db=db; }

    public record Settings(boolean likesEnabled,boolean commentsEnabled,boolean reportsEnabled) {}

    public Settings settings() {
        return db.find("""
            SELECT likes_enabled,comments_enabled,reports_enabled FROM school_class WHERE id=?
            """,viewer().cohort()).map(row->new Settings(
                enabled(row,"likes_enabled"),enabled(row,"comments_enabled"),enabled(row,"reports_enabled")
            )).orElse(new Settings(true,true,true));
    }

    private boolean enabled(Map<String,Object> row,String key) {
        return Store.bool(row.get(key));
    }

    public Map<String,Object> lockVisible(String post) {
        return db.row("SELECT owner_id FROM posts WHERE id=? AND class_id=? AND (state='ACTIVE' AND visibility='PUBLIC') FOR UPDATE",post,viewer().cohort());
    }

    public static boolean flag(Map<String,Object> input,String field) {
        if(input.get(field) instanceof Boolean value) return value;
        throw bad(field + " 需要布尔值");
    }

    static String optionalId(Map<String,Object> input,String field) {
        return input.get(field)==null ? null : identifier(input,field);
    }
}
