package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.Store;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;

class ReviewsScheduleTest {
    private static final String OWNER = "learner";
    private static final String POINT = "11111111-1111-4111-8111-111111111111";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private ScheduleStore db;
    private Reviews reviews;

    @BeforeEach void login() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(new CurrentUser(OWNER,"STUDENT","ACTIVE",false),null,List.of()));
        db = new ScheduleStore();
        reviews = new Reviews(db,"Asia/Shanghai",new ExpressionAnalysis(),null);
    }

    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    @Test void missedRatingCreatesPendingReviewForTheNextDay() {
        reviews.apply("recitation-1",null,List.of(rating("MISSED")));
        assertEquals(1, db.inserts.size());
        Object[] inserted = db.inserts.getFirst();
        assertEquals(OWNER, inserted[1]);
        assertEquals(POINT, inserted[2]);
        assertEquals("MISSED", inserted[3]);
        assertEquals(today().plusDays(1), inserted[4]);
        assertEquals(0, inserted[5]);
        assertTrue(db.updates.isEmpty(), "first assessment must insert rather than duplicate a review");
        assertEquals(1, db.histories.size());
    }

    @Test void defaultIntervalsSurfaceAsNextDayThenThreeThenSevenDays() {
        assertEquals(today().plusDays(1), dueAfter("MISSED",null,false));
        assertEquals(today().plusDays(2), dueAfter("UNSURE",null,false));
        assertEquals(today().plusDays(3), dueAfter("MASTERED",null,false));
        var prior = new HashMap<String,Object>();
        prior.put("id","review-1");
        prior.put("stage",1);
        assertEquals(today().plusDays(7), dueAfter("MASTERED",prior,true));
    }

    @Test void laterSelfAssessmentUpdatesTheSameReviewAndKeepsItPending() {
        reviews.apply("recitation-1",null,List.of(rating("MISSED")));
        String reviewId = (String) db.inserts.getFirst()[0];
        reviews.apply("recitation-2",reviewId,List.of(rating("MASTERED")));
        assertEquals(1, db.inserts.size(), "re-assessment must not insert a second review row");
        Object[] updated = db.updates.getFirst();
        assertTrue(db.updateSql.contains("state='PENDING'"), "mastered ratings still schedule a later pending review");
        assertEquals("MASTERED", updated[0]);
        assertEquals(1, updated[1]);
        assertEquals(today().plusDays(3), updated[2]);
        assertEquals(reviewId, updated[3]);
    }

    @Test void overduePendingReviewsStayPendingAndAreDueNow() {
        @SuppressWarnings("unchecked")
        var rows = (List<Map<String,Object>>) reviews.list();
        assertEquals(2, rows.size());
        Map<String,Object> overdue = rows.getFirst();
        assertEquals("PENDING", overdue.get("state"));
        assertEquals(true, overdue.get("dueNow"));
        Map<String,Object> mastered = rows.get(1);
        assertEquals("MASTERED", mastered.get("state"));
        assertEquals(false, mastered.get("dueNow"));
        assertTrue(db.updates.isEmpty(), "listing overdue reviews must not auto-master them");
    }

    private LocalDate dueAfter(String rating, Map<String,Object> existing, boolean practice) {
        db.reset();
        db.existing = existing;
        reviews.apply("recitation", practice && existing!=null ? (String)existing.get("id") : null, List.of(rating(rating)));
        return (LocalDate) (existing==null ? db.inserts.getFirst()[4] : db.updates.getFirst()[2]);
    }

    private static Map<String,Object> rating(String result) {
        return Map.of("knowledgePointId",POINT,"result",result);
    }

    private static LocalDate today() { return LocalDate.now(ZONE); }

    private static final class ScheduleStore extends Store {
        Map<String,Object> existing;
        final List<Object[]> inserts = new ArrayList<>();
        final List<Object[]> updates = new ArrayList<>();
        final List<Object[]> histories = new ArrayList<>();
        String updateSql = "";

        ScheduleStore() { super(null,null); }

        void reset() {
            existing = null;
            inserts.clear();
            updates.clear();
            histories.clear();
            updateSql = "";
        }

        @Override public Optional<Map<String,Object>> find(String sql, Object... args) {
            if (sql.contains("FROM reviews WHERE owner_id=? AND knowledge_point_id=?")) {
                return Optional.ofNullable(existing==null ? null : new HashMap<>(existing));
            }
            throw new AssertionError(sql);
        }

        @Override public List<Map<String,Object>> list(String sql, Object... args) {
            if (sql.contains("FROM reviews r JOIN knowledge_point")) {
                var overdue = new HashMap<String,Object>();
                overdue.put("id","overdue");
                overdue.put("materialState","ACTIVE");
                overdue.put("point","测试知识点");
                overdue.put("state","PENDING");
                overdue.put("due",today().minusDays(2).toString());
                overdue.put("intervals",null);
                var mastered = new HashMap<String,Object>();
                mastered.put("id","mastered");
                mastered.put("state","MASTERED");
                mastered.put("due",today().minusDays(2).toString());
                mastered.put("intervals",null);
                return List.of(overdue, mastered);
            }
            throw new AssertionError(sql);
        }

        @Override public int run(String sql, Object... args) {
            if (sql.startsWith("INSERT INTO reviews")) {
                inserts.add(args);
                existing = new HashMap<>(Map.of("id",args[0],"stage",args[5]));
                return 1;
            }
            if (sql.startsWith("UPDATE reviews SET rating=?")) {
                updateSql = sql;
                updates.add(args);
                existing.put("stage", args[1]);
                return 1;
            }
            if (sql.startsWith("INSERT INTO review_history")) {
                histories.add(args);
                return 1;
            }
            throw new AssertionError(sql);
        }
    }
}
