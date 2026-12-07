package cn.zhishi.ai;

import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.time.Clock;
import java.time.InstantSource;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class ClassAiDailyUsage {
    private final Store db;
    private final Clock clock;

    @Autowired
    ClassAiDailyUsage(Store db, @Value("${app.timezone}") String zone) {
        this(db, zone, InstantSource.system());
    }

    ClassAiDailyUsage(Store db, String zone, InstantSource time) {
        this.db = db;
        this.clock = time.withZone(ZoneId.of(zone));
    }

    Map<String,Object> summary(String classId) {
        return db.row("""
            SELECT c.daily_ai_limit AS dailyLimit, COALESCE(SUM(u.calls),0) AS todayCalls
            FROM school_class c LEFT JOIN class_ai_daily_usage u ON u.class_id=c.id AND u.usage_date=?
            WHERE c.id=? GROUP BY c.id
            """, LocalDate.now(clock), classId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public boolean beginAttempt(String classId, String student, BooleanSupplier authorized) {
        // Configuration changes take the class's write lock. Only this student's counter needs a write lock.
        var settings = db.row("SELECT daily_ai_limit FROM school_class WHERE id=? FOR SHARE", classId);
        if (!authorized.getAsBoolean()) return false;
        var date = LocalDate.now(clock);
        var limit = settings.get("daily_ai_limit");
        db.run("""
            INSERT INTO class_ai_daily_usage(class_id,usage_date,student_id) VALUES(?,?,?)
            ON DUPLICATE KEY UPDATE calls=calls
            """, classId, date, student);
        int counted = db.run("""
            UPDATE class_ai_daily_usage SET calls=calls+1 WHERE class_id=? AND usage_date=? AND student_id=?
            AND (? IS NULL OR calls<?)
            """, classId, date, student, limit, limit);
        if (counted == 0) throw new Exhausted();
        return true;
    }

    static final class Exhausted extends ApiProblem {
        Exhausted() {
            super(429, "CLASS_AI_DAILY_LIMIT", "本班今日的个人 AI 调用次数已达上限，可继续手选自评或选择其他可用来源");
        }
    }
}
