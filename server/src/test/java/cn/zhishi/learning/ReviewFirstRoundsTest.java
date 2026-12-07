package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.Store;
import cn.zhishi.core.Api;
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

class ReviewFirstRoundsTest {
    private static final String A="00000000-0000-4000-8000-000000000001";
    private static final String B="00000000-0000-4000-8000-000000000002";
    private static final String C="00000000-0000-4000-8000-000000000003";
    private static final String BODY="互斥是一次只允许一个线程访问。";
    private static final String EXAMPLE="例如两个线程竞争同一把锁。";

    @BeforeEach void login() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(new CurrentUser("learner","STUDENT","ACTIVE",false),null,List.of()));
    }

    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    @Test void exampleCountsOnlyIfItAppearsInTheIndependentRound() {
        var reviews=new Reviews(null,"Asia/Shanghai",new ExpressionAnalysis(),null);
        var first=challenge(A,BODY,"");
        assertEquals("GAINED",exampleStatus(reviews.challengeDiff(first,challenge(B,BODY+EXAMPLE,""),"version",List.of("互斥"))));
        assertEquals("MISSING",exampleStatus(reviews.challengeDiff(first,challenge(B,BODY,EXAMPLE),"version",List.of("互斥"))));
    }

    @Test void invalidConditionsHaveNoProgressSignals() {
        var reviews=new Reviews(null,"Asia/Shanghai",new ExpressionAnalysis(),null);
        var first=challenge(A,BODY,"");
        var candidate=challenge(B,BODY+EXAMPLE,"");
        for (var field:Map.<String,Object>of("flow","LEGACY","mode","HINT","challengeSealed",false,
                "text","  ","versionId","another-version","id",A).entrySet()) {
            var invalid=new HashMap<>(candidate);
            invalid.put(field.getKey(),field.getValue());
            var result=reviews.challengeDiff(first,invalid,"version",List.of("互斥"));
            assertFalse(result.comparable(),field.getKey());
            assertTrue(result.structure().isEmpty(),field.getKey());
        }
        assertFalse(reviews.challengeDiff(null,candidate,"version",List.of()).comparable());
    }

    @Test void defaultsToLatestPracticeAndAnchorsAnOlderPracticeWhenRequested() {
        var reviews=new Reviews(new HistoryStore(),"Asia/Shanghai",new ExpressionAnalysis(),null);
        var latest=reviews.firstRoundComparison("review",null,"class");
        assertEquals(C,id(latest,"current"));
        assertEquals(B,id(latest,"previous"));
        assertTrue(((Reviews.Diff)latest.get("challengeDiff")).comparable());
        var older=reviews.firstRoundComparison("review",B,"class");
        assertEquals(B,id(older,"current"));
        assertEquals(A,id(older,"previous"));
        var snapshot=(Map<?,?>)older.get("current");
        assertEquals("看词后补充",snapshot.get("supplementBody"));
        assertFalse(snapshot.containsKey("historyId"));
        assertFalse(snapshot.containsKey("challengeSealed"));
        assertEquals(404,assertThrows(cn.zhishi.common.ApiSupport.ApiProblem.class,
            ()->reviews.firstRoundComparison("review",A,"class")).status);
        assertEquals(404,assertThrows(cn.zhishi.common.ApiSupport.ApiProblem.class,
            ()->reviews.firstRoundComparison("review",null,"different-class")).status);
    }

    private static String id(Map<String,Object> comparison,String key) {
        return (String)((Map<?,?>)comparison.get(key)).get("id");
    }

    private static String exampleStatus(Reviews.Diff diff) {
        return diff.structure().stream().filter(signal->"EXAMPLE".equals(signal.kind())).findFirst().orElseThrow().status();
    }

    private static Map<String,Object> challenge(String id,String text,String supplement) {
        return Map.of("id",id,"mode","CHALLENGE","flow","F3_V02","challengeSealed",true,
            "versionId","version","text",text,"supplementBody",supplement,"historyId",id,"created",id);
    }

    private static final class HistoryStore extends Store {
        HistoryStore() { super(null,null); }

        @Override public Map<String,Object> row(String sql,Object...args) {
            if (sql.contains("FROM reviews r")) {
                assertEquals(List.of("review","learner"),List.of(args));
                return new HashMap<>(Map.of("id","review","classId","class","versionId","version","point","互斥","state","PENDING","due","2099-01-01"));
            }
            assertScope(sql,args);
            assertTrue(sql.contains("h.action='PRACTICE' AND r.review_id=h.review_id AND r.id=?"));
            if (!B.equals(args[2])) throw Api.missing();
            return challenge(B,BODY,"看词后补充");
        }

        @Override public Optional<Map<String,Object>> find(String sql,Object...args) {
            assertScope(sql,args);
            assertTrue(sql.contains("ORDER BY h.created_at DESC,h.id DESC LIMIT 1"));
            if (args.length==2) return Optional.of(challenge(C,BODY+EXAMPLE,""));
            assertTrue(sql.contains("h.created_at<? OR (h.created_at=? AND h.id<?)"));
            assertEquals(args[2],args[3]);
            assertEquals(args[3],args[4]);
            return Optional.of(B.equals(args[4]) ? challenge(A,BODY,"") : challenge(B,BODY,"看词后补充"));
        }

        private static void assertScope(String sql,Object[] args) {
            assertTrue(sql.contains("h.review_id=? AND r.user_id=? AND r.state='COMPLETED' AND r.deleted=FALSE"));
            assertEquals(List.of("review","learner"),List.of(args[0],args[1]));
        }
    }
}
