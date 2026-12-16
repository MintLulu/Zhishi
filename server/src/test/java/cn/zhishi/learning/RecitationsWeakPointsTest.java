package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.Store;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;

class RecitationsWeakPointsTest {
    private String lastSql;
    private Recitations recitations;

    @BeforeEach void login() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(new CurrentUser("learner","STUDENT","ACTIVE",false),null,List.of()));
        recitations = new Recitations(new Store(null,null) {
            @Override public List<Map<String,Object>> list(String sql, Object... args) {
                lastSql = sql;
                assertEquals("learner", args[0]);
                return List.of();
            }
        }, null, null, null, null);
    }

    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    @Test void weakPointsKeepLatestRatingAndDropMasteredDuplicates() {
        recitations.weakPoints(null, 1, 20);
        assertTrue(lastSql.contains("PARTITION BY p.id"), "one weak-point row per knowledge point");
        assertTrue(lastSql.contains("latestResult IN ('MISSED','UNSURE')"), "mastered latest ratings must leave the weak list");
    }
}
