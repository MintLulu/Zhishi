package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.Store;
import java.util.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static org.junit.jupiter.api.Assertions.*;

//update-begin---author:codex ---date:20261207  for：【F2】增加知识库失效材料状态回归测试-----------
class LibraryAvailabilityTest {
    private static final String COURSE = "11111111-1111-4111-8111-111111111111";
    private static final String CHAPTER = "22222222-2222-4222-8222-222222222222";
    private final AvailabilityStore db = new AvailabilityStore();
    private final Library library = new Library(db, null);

    @BeforeEach void bindClassContext() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser("student-1", "STUDENT", "ACTIVE", false), null, List.of()));
        var request = new MockHttpServletRequest();
        request.setAttribute("cn.zhishi.classes.ClassScope.scope", "class-1");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach void clearClassContext() {
        RequestContextHolder.resetRequestAttributes();
        SecurityContextHolder.clearContext();
    }

    @Test void detailsRetainsUnavailableAssociationAsSafeRemovablePlaceholder() {
        @SuppressWarnings("unchecked")
        var course = (Map<String, Object>) library.details(COURSE);
        @SuppressWarnings("unchecked")
        var chapters = (List<Map<String, Object>>) course.get("chapters");
        @SuppressWarnings("unchecked")
        var materials = (List<Map<String, Object>>) chapters.getFirst().get("materials");

        assertEquals(2, materials.size(), "both active and unavailable associations should remain visible");
        Map<String, Object> active = materials.stream().filter(row -> "material-active".equals(row.get("id"))).findFirst().orElseThrow();
        assertEquals(true, active.get("available"));
        assertEquals("Visible version", active.get("title"));
        assertEquals(3, active.get("version"));

        Map<String, Object> unavailable = materials.stream().filter(row -> "material-unavailable".equals(row.get("id"))).findFirst().orElseThrow();
        assertEquals(false, unavailable.get("available"));
        assertEquals(Set.of("id", "available"), unavailable.keySet(),
            "unavailable rows must only contain IDs needed to remove the link and availability state");
    }

    private static final class AvailabilityStore extends Store {
        AvailabilityStore() { super(null, null); }

        @Override public Map<String, Object> row(String sql, Object... args) {
            if (sql.contains("FROM library_courses"))
                return new LinkedHashMap<>(Map.of("id", COURSE, "owner_id", "student-1", "title", "Course", "description", "", "archived", false));
            throw new AssertionError("Unexpected row query: " + sql);
        }

        @Override public List<Map<String, Object>> list(String sql, Object... args) {
            if (sql.contains("FROM library_chapters"))
                return new ArrayList<>(List.of(new LinkedHashMap<>(Map.of("id", CHAPTER, "title", "Chapter", "archived", false))));
            if (sql.contains("FROM library_materials lm")) {
                if (!sql.contains("LEFT JOIN material"))
                    return new ArrayList<>(List.of(activeMaterial()));
                return new ArrayList<>(List.of(activeMaterial(), unavailableMaterial()));
            }
            if (sql.contains("FROM library_entries")) return new ArrayList<>();
            throw new AssertionError("Unexpected list query: " + sql);
        }

        private Map<String, Object> activeMaterial() {
            return new LinkedHashMap<>(Map.of("id", "material-active", "chapterId", CHAPTER,
                "available", true, "title", "Visible version", "version", 3, "source", "EXISTING"));
        }

        private Map<String, Object> unavailableMaterial() {
            return new LinkedHashMap<>(Map.of("id", "material-unavailable", "chapterId", CHAPTER,
                "available", false,
                "title", "Private title", "version", "Private version", "extracted_text", "Private content",
                "knowledge_points", "Private points", "source", "EXISTING"));
        }
    }
}
//update-end---author:codex ---date:20261207  for：【F2】增加知识库失效材料状态回归测试-----------
