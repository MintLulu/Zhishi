package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 关键词模块 白盒测试（基本路径法 + TDD 风格）——维护部分。
 *
 * <p>关键词是「用户 + 材料版本」维度的私有数据：学生针对特定材料版本维护个人关键词，支持
 * 新增、修改与清空（保存即整体替换，先按 {@code user_id + version_id} 删除旧词再按顺序重插）。
 * 教师等非学生角色无权读写，且操作仅作用于当前用户自己的关键词，不污染他人数据。
 *
 * <pre>
 * 方法            V(G)  独立路径                  测试用例
 * words            2  W1..W2                     wordsReturnsOwnTermsForVersion、wordsRejectedForNonStudent
 * terms            1  T1                         termsEndpointReturnsWrappedTerms
 * saveTerms        2  S1..S2                     replaceTermsDeletesThenReinserts（新增/修改/清空/去重）、
 *                                                replaceTermsRejectedForNonStudent
 * replaceTerms     2  R1..R2                     replaceTermsDeletesThenReinserts、replaceTermsRejectsInvalidTerms
 * </pre>
 */
class KeywordsTest {
    private static final String UID = "00000000-0000-0000-0000-000000000001";
    private static final String MATERIAL = "11111111-1111-4111-8111-111111111111";
    private static final String VERSION = "22222222-2222-4222-8222-222222222222";
    private static final String CLASS_ID = "44444444-4444-4444-8444-444444444444";

    private final MemoryStore db = new MemoryStore();
    private final ClassScope scope = new ClassScope(db) {
        @Override public void require(String id) {}
        @Override public boolean permits(CurrentUser user, String id) { return true; }
    };
    private final Materials materials = new Materials(db, scope, null);

    @BeforeEach void login() { login(UID, "STUDENT"); }
    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    private void login(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    // ─── 读取 words / terms ───

    @Test
    @DisplayName("关键词 W1：学生读取本人+版本维度的私有关键词")
    void wordsReturnsOwnTermsForVersion() {
        // Given 当前学生在该版本下维护了两个关键词
        db.keywords.add("细胞核");
        db.keywords.add("线粒体");

        // When
        List<String> terms = materials.words(VERSION);

        // Then 查询严格限定 user_id + version_id
        assertEquals(List.of("细胞核", "线粒体"), terms);
        assertEquals(UID, db.termQueryUserId);
        assertEquals(VERSION, db.termQueryVersionId);
    }

    @Test
    @DisplayName("关键词 W2：非学生（教师）不可读取关键词 → 403 FORBIDDEN")
    void wordsRejectedForNonStudent() {
        login(UID, "TEACHER");

        ApiProblem problem = assertThrows(ApiProblem.class, () -> materials.words(VERSION));

        assertEquals(403, problem.status);
        assertEquals("FORBIDDEN", problem.code);
    }

    @Test
    @DisplayName("关键词 T1：GET my-keywords 以 terms 包装返回本人关键词")
    void termsEndpointReturnsWrappedTerms() {
        db.keywords.add("细胞核");

        assertEquals(Map.of("terms", List.of("细胞核")), materials.terms(VERSION));
    }

    // ─── 保存 saveTerms（新增 / 修改 / 清空 / 去重 / 私有性） ───

    @Test
    @DisplayName("关键词 S1：保存 = 删除旧词后按顺序重插（覆盖新增/修改/清空）")
    void replaceTermsDeletesThenReinserts() {
        // Given 该版本下已有旧词，保存为新列表
        db.keywords.add("旧词");

        // When
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) materials.replaceTerms(VERSION, Map.of("terms", List.of("细胞核", "线粒体")));

        // Then 先删旧词、再按顺序重插，作用域为 user_id + version_id
        assertEquals(List.of("细胞核", "线粒体"), result.get("terms"));
        assertEquals(UID, db.deleteUserId);
        assertEquals(VERSION, db.deleteVersionId);
        assertEquals(List.of("细胞核", "线粒体"), db.insertedTerms);
        assertEquals(List.of(0, 1), db.insertedOrders);
        assertEquals(UID, db.insertUserId);
        assertEquals(VERSION, db.insertVersionId);
    }

    @Test
    @DisplayName("关键词 S1a：保存时按小写去重，保留首次出现的大小写")
    void replaceTermsDeduplicatesCaseInsensitively() {
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) materials.replaceTerms(VERSION, Map.of("terms", List.of("DNA", "dna", "Dna", "RNA")));

        assertEquals(List.of("DNA", "RNA"), result.get("terms"));
        assertEquals(List.of("DNA", "RNA"), db.insertedTerms);
    }

    @Test
    @DisplayName("关键词 S1b：空列表 = 清空该版本全部个人关键词")
    void replaceTermsClearsWhenEmpty() {
        db.keywords.add("细胞核");

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) materials.replaceTerms(VERSION, Map.of("terms", List.of()));

        assertEquals(List.of(), result.get("terms"));
        assertTrue(db.keywords.isEmpty());
        assertTrue(db.insertedTerms.isEmpty());
    }

    @Test
    @DisplayName("关键词 S2：非学生（教师）不可保存关键词 → 403 FORBIDDEN")
    void replaceTermsRejectedForNonStudent() {
        // Given 教师对班级材料可读，但关键词维护仍拒绝
        db.sourceType = "TEACHER_CLASS";
        db.visibility = "CLASS";
        db.classId = CLASS_ID;
        login(UID, "TEACHER");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> materials.replaceTerms(VERSION, Map.of("terms", List.of("细胞核"))));

        assertEquals(403, problem.status);
        assertEquals("FORBIDDEN", problem.code);
        assertTrue(db.insertedTerms.isEmpty());
    }

    // ─── 入参校验 replaceTerms ───

    @Test
    @DisplayName("关键词 R2：terms 非法（非列表/空白/超长/超量）→ 400")
    void replaceTermsRejectsInvalidTerms() {
        // 非列表
        ApiProblem notList = assertThrows(ApiProblem.class,
            () -> materials.replaceTerms(VERSION, Map.of("terms", "不是列表")));
        assertEquals(400, notList.status);

        // 空白词
        assertThrows(ApiProblem.class,
            () -> materials.replaceTerms(VERSION, Map.of("terms", List.of("   "))));

        // 单个词超长（>120）
        assertThrows(ApiProblem.class,
            () -> materials.replaceTerms(VERSION, Map.of("terms", List.of("x".repeat(121)))));

        // 数量超限（>100）
        assertThrows(ApiProblem.class,
            () -> materials.replaceTerms(VERSION, Map.of("terms", Collections.nCopies(101, "词"))));
    }

    /** 记录关键词 SQL 与数据的内存 Store。 */
    private static final class MemoryStore extends Store {
        String sourceType = "STUDENT_PERSONAL", state = "ACTIVE", visibility = "PRIVATE";
        String ownerId = UID, classId;
        final List<String> keywords = new ArrayList<>();
        String termQueryUserId, termQueryVersionId;
        String deleteUserId, deleteVersionId;
        String insertUserId, insertVersionId;
        final List<String> insertedTerms = new ArrayList<>();
        final List<Integer> insertedOrders = new ArrayList<>();
        final List<Map<String, Object>> points = new ArrayList<>();
        MemoryStore() { super(null, null); }

        @Override public Map<String, Object> row(String sql, Object... args) {
            if (sql.contains("FROM app_user WHERE id=? FOR UPDATE")) {
                return Map.of("id", args[0]);
            }
            if (sql.contains("FROM material m JOIN material_version v")) {
                return versionRow((String) args[0]);
            }
            throw new AssertionError("Unexpected row query: " + sql);
        }

        @Override public List<Map<String, Object>> list(String sql, Object... args) {
            if (sql.contains("SELECT term FROM student_keyword")) {
                termQueryUserId = (String) args[0];
                termQueryVersionId = (String) args[1];
                return keywords.stream().map(term -> Map.<String, Object>of("term", term)).toList();
            }
            if (sql.contains("FROM knowledge_point")) {
                String versionId = (String) args[0];
                return points.stream().filter(p -> versionId.equals(p.get("versionId"))).toList();
            }
            return List.of();
        }

        @Override public int run(String sql, Object... args) {
            if (sql.contains("DELETE FROM student_keyword")) {
                deleteUserId = (String) args[0];
                deleteVersionId = (String) args[1];
                keywords.clear();
                return 1;
            }
            if (sql.contains("INSERT INTO student_keyword")) {
                insertUserId = (String) args[1];
                insertVersionId = (String) args[2];
                insertedTerms.add((String) args[3]);
                insertedOrders.add((Integer) args[4]);
                keywords.add((String) args[3]);
                return 1;
            }
            return 1;
        }

        private Map<String, Object> versionRow(String versionId) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", MATERIAL);
            row.put("versionId", versionId);
            row.put("versionNo", 1);
            row.put("version", 1);
            row.put("title", "材料");
            row.put("materialState", state);
            row.put("sourceType", sourceType);
            row.put("ownerId", ownerId);
            row.put("visibility", visibility);
            row.put("classId", classId);
            row.put("archived", false);
            return row;
        }
    }
}
