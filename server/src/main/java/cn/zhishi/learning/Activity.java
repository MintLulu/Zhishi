package cn.zhishi.learning;

import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.bad;
import cn.zhishi.common.Store;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class Activity {
    private final Store db;
    private final ZoneId zone;

    public Activity(Store db, @Value("${app.timezone}") String zone) {
        this.db = db;
        this.zone = ZoneId.of(zone);
    }

    public record LearningDay(String day, long recitations, long focusMs, long reviews) {}
    public record LearningActivity(List<LearningDay> days, long pending, long mastered) {}
    public record ClassDay(String day, long registrations, long posts, long comments) {}
    public record CourseCount(String course, long count) {}
    public record ClassActivity(List<ClassDay> days, List<CourseCount> courses) {}

    @GetMapping("/overview/activity")
    public LearningActivity learning(@RequestParam(defaultValue="7") int period) {
        if (period!=7 && period!=30 && period!=90) throw bad("仅支持查看最近 7、30 或 90 天");
        String owner = viewer().id();
        var rows = window(period, """
            SELECT d.day,
                (SELECT COUNT(*) FROM recitation r
                 WHERE r.user_id=? AND r.state='COMPLETED' AND r.deleted=FALSE AND r.updated_at>=d.starts AND r.updated_at<d.ends) AS recitations,
                (SELECT COALESCE(SUM(e.millis),0) FROM studies s JOIN study_events e ON e.study_id=s.id
                 WHERE s.owner_id=? AND s.state<>'DELETED' AND e.created_at>=d.starts AND e.created_at<d.ends) AS focusMs,
                (SELECT COUNT(*) FROM reviews r JOIN review_history h ON h.review_id=r.id
                 LEFT JOIN recitation original ON original.id=h.recitation_id AND original.state='COMPLETED' AND original.deleted=FALSE
                 WHERE r.owner_id=? AND (h.action='RECALL' OR (h.action='PRACTICE' AND original.id IS NOT NULL)) AND h.created_at>=d.starts AND h.created_at<d.ends) AS reviews
            FROM dates d ORDER BY d.day
            """, owner, owner, owner);
        var days = rows.stream().map(row -> new LearningDay(
            (String)row.get("day"), amount(row,"recitations"), amount(row,"focusMs"), amount(row,"reviews"))).toList();
        var counts = db.row("""
            SELECT COALESCE(SUM(rating<>'MASTERED'),0) AS pending, COALESCE(SUM(rating='MASTERED'),0) AS mastered
            FROM reviews WHERE owner_id=?
            """, owner);
        return new LearningActivity(days, amount(counts,"pending"), amount(counts,"mastered"));
    }

    @GetMapping("/overview/courses")
    public List<CourseCount> learningCourses() {
        return db.list("""
            SELECT course.name COLLATE utf8mb4_bin AS course,COUNT(*) AS count
            FROM recitation r JOIN material_version v ON v.id=r.version_id JOIN material m ON m.id=v.material_id JOIN course ON course.id=COALESCE(v.course_id,m.course_id)
            WHERE r.user_id=? AND r.state='COMPLETED' AND r.deleted=FALSE
            GROUP BY course.name COLLATE utf8mb4_bin ORDER BY count DESC,course
            """,viewer().id()).stream().map(row->new CourseCount((String)row.get("course"),amount(row,"count"))).toList();
    }

    @GetMapping("/admin/activity")
    public ClassActivity classroom(@RequestParam(defaultValue="7") int days) {
        if (days != 7 && days != 14) throw bad("仅支持查看最近 7 或 14 天");
        String cohort = viewer().cohort();
        var rows = window(days, """
            SELECT d.day,
                (SELECT COUNT(*) FROM class_membership m
                 WHERE m.class_id=? AND EXISTS (SELECT 1 FROM app_user u WHERE u.id=m.user_id AND u.role='STUDENT') AND m.joined_at>=d.starts AND m.joined_at<d.ends) AS registrations,
                (SELECT COUNT(*) FROM posts p
                 WHERE p.class_id=? AND p.state='ACTIVE' AND p.visibility='PUBLIC' AND p.created_at>=d.starts AND p.created_at<d.ends) AS posts,
                (SELECT COUNT(*) FROM posts p JOIN comments c ON c.post_id=p.id
                 WHERE p.class_id=? AND p.state='ACTIVE' AND p.visibility='PUBLIC' AND c.state='ACTIVE' AND c.visibility='PUBLIC'
                   AND c.created_at>=d.starts AND c.created_at<d.ends) AS comments
            FROM dates d ORDER BY d.day
            """, cohort, cohort, cohort);
        var distribution = db.list("""
            SELECT course.name COLLATE utf8mb4_bin AS course,COUNT(*) AS count
            FROM material m JOIN material_version v ON v.id=m.current_version_id JOIN course ON course.id=COALESCE(v.course_id,m.course_id)
            WHERE m.class_id=? AND m.source_type='TEACHER_CLASS' AND m.state='ACTIVE'
            GROUP BY course.name COLLATE utf8mb4_bin ORDER BY count DESC,course
            """, cohort).stream().map(row -> new CourseCount((String)row.get("course"),amount(row,"count"))).toList();
        return new ClassActivity(rows.stream().map(row -> new ClassDay((String)row.get("day"),
            amount(row,"registrations"), amount(row,"posts"), amount(row,"comments"))).toList(), distribution);
    }

    private List<Map<String,Object>> window(int count, String query, String... scope) {
        LocalDate start = LocalDate.now(zone).minusDays(count - 1L);
        var rows = new ArrayList<String>(count);
        var params = new ArrayList<Object>();
        for (int index = 0; index < count; index++) {
            LocalDate day = start.plusDays(index);
            rows.add("SELECT ? AS day,CAST(? AS DATETIME(3)) AS starts,CAST(? AS DATETIME(3)) AS ends");
            params.add(day.toString());
            params.add(Timestamp.from(day.atStartOfDay(zone).toInstant()));
            params.add(Timestamp.from(day.plusDays(1).atStartOfDay(zone).toInstant()));
        }
        params.addAll(List.of(scope));
        return db.list("WITH dates AS (" + String.join(" UNION ALL ", rows) + ") " + query, params.toArray());
    }

    private long amount(Map<String,Object> row, String key) {
        return ((Number)row.get(key)).longValue();
    }
}
