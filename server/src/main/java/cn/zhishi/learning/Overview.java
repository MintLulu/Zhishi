package cn.zhishi.learning;

import static cn.zhishi.account.Security.viewer;
import cn.zhishi.common.Store;
import java.time.*;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/overview")
public class Overview {
    private final Store db;
    private final ZoneId zone;
    public Overview(Store db,@Value("${app.timezone}") String zone) { this.db=db; this.zone=ZoneId.of(zone); }
    @GetMapping public Object overview() {
        String id=viewer().id();
        LocalDate today=LocalDate.now(zone);
        return Map.of(
            "recitations",db.count("SELECT COUNT(*) FROM recitation WHERE user_id=? AND state='COMPLETED' AND deleted=FALSE",id),
            "studies",db.count("SELECT COUNT(*) FROM studies WHERE owner_id=? AND state='ENDED'",id),
            "focusMs",db.count("SELECT COALESCE(SUM(confirmed_ms),0) FROM studies WHERE owner_id=? AND state<>'DELETED'",id),
            "due",db.count("SELECT COUNT(*) FROM reviews r JOIN knowledge_point k ON k.id=r.knowledge_point_id JOIN material_version v ON v.id=k.version_id JOIN material m ON m.id=v.material_id WHERE r.owner_id=? AND r.state='PENDING' AND r.due<=? AND m.state='ACTIVE' AND (m.owner_id=r.owner_id OR ((m.class_id IS NOT NULL OR m.class_shared) AND EXISTS (SELECT 1 FROM class_membership cm JOIN school_class sc ON sc.id=cm.class_id WHERE cm.class_id=COALESCE(m.class_id,m.context_class_id) AND cm.user_id=r.owner_id AND cm.state='ACTIVE' AND sc.status='ACTIVE')))",id,today),
            "posts",db.count("SELECT COUNT(*) FROM posts WHERE owner_id=? AND state='ACTIVE' AND visibility='PUBLIC'",id),
            "today",today);
    }
}
