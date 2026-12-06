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
            "focusMs",db.count("SELECT COALESCE(SUM(confirmed_ms),0) FROM studies WHERE owner_id=? AND state='ENDED'",id),
            "due",db.count("SELECT COUNT(*) FROM reviews WHERE owner_id=? AND state='PENDING' AND due<=?",id,today),
            "posts",db.count("SELECT COUNT(*) FROM posts WHERE owner_id=? AND state='ACTIVE' AND visibility='PUBLIC'",id),
            "today",today);
    }
}
