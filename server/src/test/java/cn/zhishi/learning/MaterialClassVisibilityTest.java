package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;

class MaterialClassVisibilityTest {
    @Test void classListFiltersPrivateMaterialsButPersonalListKeepsOwnerMaterials() {
        var db = new QueryStore();
        var scope = new ClassScope(db) { @Override public void require(String id) {} };
        var materials = new Materials(db, scope, null);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser("student-1", "STUDENT", "ACTIVE", false), null, List.of()));
        try {
            materials.list("11111111-1111-4111-8111-111111111111", null, null, false, "", 1, 20);
            assertTrue(db.sql.contains("AND (m.visibility='CLASS' OR m.class_shared)"), db.sql);
            materials.list(null, null, "PERSONAL", false, "", 1, 20);
            assertTrue(db.sql.contains("m.owner_id=?"));
            assertFalse(db.sql.contains("AND (m.visibility='CLASS' OR m.class_shared)"));
        } finally { SecurityContextHolder.clearContext(); }
    }
    private static class QueryStore extends Store {
        String sql;
        QueryStore() { super(null, null); }
        @Override public List<Map<String,Object>> list(String sql, Object... args) { this.sql=sql; return List.of(); }
    }
}
