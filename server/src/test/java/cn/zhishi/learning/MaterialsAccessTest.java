package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 材料访问控制 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>覆盖 {@link Materials#accessible}/{@link Materials#canRead}（个人材料与班级材料的读取边界）
 * 与 {@link Library#attach}（把有权访问的班级材料关联进个人知识库）。
 *
 * <p>核心契约：关联到个人知识库的班级材料，在「退出班级」或「教师删除材料」后
 * {@code accessible(versionId)} 必须返回 {@code false}（关联记录保留，仅状态置为不可用）。
 *
 * <pre>
 * 方法            V(G)  独立路径                测试用例
 * canRead          4  A1..A4                   personalMaterialAccessibleToOwnerOnly、classMaterialAccessibleToMemberUntilLeavingClass、
 *                                             teacherDeletedMaterialIsInaccessible、archivedClassMaterialHiddenFromStudentButVisibleToTeacher
 * attach           2  L1..L2                   attachLinksAccessibleClassMaterial、attachRejectsInaccessibleMaterial
 * </pre>
 */
class MaterialsAccessTest {
    private static final String CHAPTER = "66666666-6666-4666-8666-666666666666";
    private static final String MATERIAL = "77777777-7777-4777-8777-777777777777";
    private static final String VERSION = "88888888-8888-4888-8888-888888888888";
    private static final String CLASS_ID = "99999999-9999-4999-8999-999999999999";

    private final MemoryStore db = new MemoryStore();
    private boolean member = true;
    private final ClassScope scope = new ClassScope(db) {
        @Override public void require(String id) {}
        @Override public boolean permits(CurrentUser user, String id) { return member; }
    };
    private final Materials materials = new Materials(db, scope, null);
    private final Library library = new Library(db, materials);

    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    private void login(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    // ─── 读取边界 canRead / accessible ───

    @Test
    @DisplayName("访问 A1：个人材料仅本人可读")
    void personalMaterialAccessibleToOwnerOnly() {
        db.sourceType = "STUDENT_PERSONAL";
        db.state = "ACTIVE";
        db.ownerId = "owner";
        db.visibility = "PRIVATE";

        login("owner", "STUDENT");
        assertTrue(materials.accessible(VERSION));

        login("other", "STUDENT");
        assertFalse(materials.accessible(VERSION));
    }

    @Test
    @DisplayName("访问 A2：班级材料成员可读，退出班级后不可读")
    void classMaterialAccessibleToMemberUntilLeavingClass() {
        db.sourceType = "TEACHER_CLASS";
        db.state = "ACTIVE";
        db.visibility = "CLASS";
        db.classId = CLASS_ID;

        login("member", "STUDENT");
        member = true;
        assertTrue(materials.accessible(VERSION), "班级成员应可访问班级材料");

        member = false;
        assertFalse(materials.accessible(VERSION), "退出班级后关联的班级材料应无法访问");
    }

    @Test
    @DisplayName("访问 A3：教师删除材料后不可读")
    void teacherDeletedMaterialIsInaccessible() {
        db.sourceType = "TEACHER_CLASS";
        db.state = "DELETED";
        db.visibility = "CLASS";
        db.classId = CLASS_ID;

        login("member", "STUDENT");
        member = true;
        assertFalse(materials.accessible(VERSION));
    }

    @Test
    @DisplayName("访问 A4：归档班级材料对学生隐藏、对教师可见")
    void archivedClassMaterialHiddenFromStudentButVisibleToTeacher() {
        db.sourceType = "TEACHER_CLASS";
        db.state = "ARCHIVED";
        db.visibility = "CLASS";
        db.classId = CLASS_ID;

        login("member", "STUDENT");
        member = true;
        assertFalse(materials.accessible(VERSION));

        login("teacher", "TEACHER");
        assertTrue(materials.accessible(VERSION));
    }

    // ─── 关联班级材料到个人知识库 attach ───

    @Test
    @DisplayName("关联 L1：有权访问的班级材料可关联进个人章节")
    void attachLinksAccessibleClassMaterial() {
        db.sourceType = "TEACHER_CLASS";
        db.state = "ACTIVE";
        db.visibility = "CLASS";
        db.classId = CLASS_ID;

        login("member", "STUDENT");
        member = true;

        library.attach(CHAPTER, MATERIAL);

        assertEquals(List.of(MATERIAL), db.links);
    }

    @Test
    @DisplayName("关联 L2：无权访问的材料拒绝关联 → 404")
    void attachRejectsInaccessibleMaterial() {
        db.sourceType = "TEACHER_CLASS";
        db.state = "ACTIVE";
        db.visibility = "CLASS";
        db.classId = CLASS_ID;

        login("member", "STUDENT");
        member = false;

        ApiProblem problem = assertThrows(ApiProblem.class, () -> library.attach(CHAPTER, MATERIAL));

        assertEquals(404, problem.status);
        assertTrue(db.links.isEmpty());
    }

    private static final class MemoryStore extends Store {
        String sourceType, state, ownerId, classId, visibility;
        final List<String> links = new ArrayList<>();
        MemoryStore() { super(null, null); }

        @Override public Optional<Map<String, Object>> find(String sql, Object... args) {
            if (sql.contains("JOIN material m ON m.id=v.material_id")) return Optional.of(accessRow());
            return Optional.empty();
        }

        @Override public Map<String, Object> row(String sql, Object... args) {
            if (sql.contains("JOIN library_courses c ON c.id=ch.course_id"))
                return Map.of("id", CHAPTER, "title", "章节", "courseTitle", "课程");
            if (sql.contains("current_version_id AS versionId")) return Map.of("versionId", VERSION);
            throw new AssertionError("Unexpected row query: " + sql);
        }

        @Override public int run(String sql, Object... args) {
            if (sql.contains("INSERT IGNORE INTO library_materials")) {
                links.add((String) args[1]);
                return 1;
            }
            return 1;
        }

        private Map<String, Object> accessRow() {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("classId", classId);
            row.put("ownerId", ownerId);
            row.put("sourceType", sourceType);
            row.put("materialState", state);
            row.put("visibility", visibility);
            return row;
        }
    }
}
