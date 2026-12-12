package cn.zhishi.social;

import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;
import cn.zhishi.common.Store;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class SocialPolicy {
    // All ordinary circle queries use alias p for the parent post.
    public static final String PUBLIC_POST = """
        (p.state='ACTIVE' AND p.visibility='PUBLIC' AND NOT p.visibility_locked AND EXISTS
         (SELECT 1 FROM school_class sc WHERE sc.id=p.class_id AND sc.status='ACTIVE' AND sc.publish_enabled))
        """;
    static final String READABLE_POST = "(" + PUBLIC_POST
        + " OR (p.owner_id=? AND p.state='ACTIVE' AND NOT p.visibility_locked))";
    private final Store db;
    public SocialPolicy(Store db) { this.db=db; }

    public record Settings(boolean likesEnabled,boolean commentsEnabled,boolean reportsEnabled,boolean publishEnabled,boolean bookmarksEnabled) {}

    public Settings settings() {
        return db.find("""
            SELECT likes_enabled,comments_enabled,reports_enabled,publish_enabled,bookmarks_enabled FROM school_class WHERE id=?
            """,viewer().cohort()).map(row->new Settings(
                enabled(row,"likes_enabled"),enabled(row,"comments_enabled"),enabled(row,"reports_enabled"),enabled(row,"publish_enabled"),enabled(row,"bookmarks_enabled")
            )).orElse(new Settings(true,true,true,true,true));
    }

    private boolean enabled(Map<String,Object> row,String key) {
        return Store.bool(row.get(key));
    }

    public Map<String,Object> lockVisible(String post) {
        db.row("SELECT id FROM school_class WHERE id=? AND status='ACTIVE' AND publish_enabled FOR SHARE",viewer().cohort());
        return db.row("SELECT p.owner_id FROM posts p WHERE p.id=? AND p.class_id=? AND "+PUBLIC_POST+" FOR UPDATE",post,viewer().cohort());
    }

    public static boolean flag(Map<String,Object> input,String field) {
        if(input.get(field) instanceof Boolean value) return value;
        throw bad(field + " 需要布尔值");
    }

    static String optionalId(Map<String,Object> input,String field) {
        return input.get(field)==null ? null : identifier(input,field);
    }
}
