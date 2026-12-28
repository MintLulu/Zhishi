package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import cn.zhishi.material.LocalKnowledgePointParser;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 材料与版本模块 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>依据需求「材料模块用于创建、查询和管理学习材料」，对 {@link Materials} 的
 * {@code create}（创建 / 个人材料与班级材料区分）、{@code createVersion}/{@code next}
 * （内容更新创建新版本、不覆盖历史版本）、{@code metadata}（管理可见性）逐条独立路径编写用例。
 *
 * <p>材料区分：
 * <ul>
 *   <li>学生（STUDENT）默认创建 {@code STUDENT_PERSONAL}（个人材料），归属本人、默认私有；</li>
 *   <li>教师（TEACHER/ADMIN）默认创建 {@code TEACHER_CLASS}（班级材料），必须对班级可见。</li>
 * </ul>
 * 材料内容更新时 {@code next()} 追加新版本而非覆盖：旧版本与已关联的复述继续指向原
 * {@code material_version} 行（复述绑定见 {@code AutoMaterialTest#recitationKeepsBoundVersionWhenMaterialGetsANewEdition}）。
 *
 * <pre>
 * 方法            V(G)  独立路径                测试用例
 * create           6  C1..C6                    createPersonalDefaultsToStudentSource、learnerCannotCreateClassMaterial、
 *                                              teacherClassMaterialDefaultsToClassVisibility、teacherMustUseClassVisibility、
 *                                              learnerClassVisibilityRequiresClass
 * next (createVersion) 6  N1..N6               createVersionAppendsNewVersionAndKeepsHistory、unchangedReplayShortCircuitsWithoutNewVersion、
 *                                              staleExpectedVersionConflicts
 * versions         1  V1                       versionsListsHistoryDescending
 * metadata         2  M1..M2                   metadataSharesPersonalMaterialToClass
 * </pre>
 */
class MaterialsVersionTest {
    private static final String MATERIAL = "11111111-1111-4111-8111-111111111111";
    private static final String VERSION = "22222222-2222-4222-8222-222222222222";
    private static final String COURSE = "33333333-3333-4333-8333-333333333333";
    private static final String CLASS_ID = "44444444-4444-4444-8444-444444444444";

    private final MemoryStore db = new MemoryStore();
    private final ClassScope scope = new ClassScope(db) {
        @Override public void require(String id) {}
        @Override public boolean permits(CurrentUser user, String id) { return true; }
    };
    private final Materials materials = new Materials(db, scope, new LocalKnowledgePointParser()) {
        @Override public Map<String, Object> detail(String id) { return Map.of("id", id); }
    };

    @BeforeEach void login() { login("owner", "STUDENT"); }
    @AfterEach void logout() {
        RequestContextHolder.resetRequestAttributes();
        SecurityContextHolder.clearContext();
    }

    private void login(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    private void selectClass(String id) {
        var request = new MockHttpServletRequest();
        request.setAttribute("cn.zhishi.classes.ClassScope.scope", id);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    // ─── 创建 create：区分个人材料与班级材料 ───

    @Test
    @DisplayName("创建 C1：学生默认创建个人材料，归属本人、私有可见、知识点手动维护")
    void createPersonalDefaultsToStudentSource() {
        // When 学生未显式指定 sourceType / visibility / classId
        var result = materials.create(Map.of("title", "个人材料", "content", "正文", "points", List.of("知识点A")));

        // Then 落库为 STUDENT_PERSONAL、PRIVATE、未共享，追加第 1 个版本并保存手动知识点
        assertEquals(db.materialId, result.get("id"));
        assertEquals(1, db.materialInserts);
        assertEquals("STUDENT_PERSONAL", db.materialSourceType);
        assertEquals("PRIVATE", db.materialVisibility);
        assertEquals("owner", db.materialOwnerId);
        assertEquals(false, db.materialClassShared);
        assertEquals(1, db.versionInserts);
        assertEquals(1, db.insertedVersionNo);
        assertEquals("MANUAL", db.mode);
        assertEquals("READY", db.status);
        assertEquals(List.of("知识点A"), db.points.stream().map(p -> p.get("pointText")).toList());
    }

    @Test
    @DisplayName("创建 C2：学生不可创建班级材料 → 403 FORBIDDEN")
    void learnerCannotCreateClassMaterial() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> materials.create(
            Map.of("title", "x", "content", "y", "sourceType", "TEACHER_CLASS")));
        assertEquals(403, problem.status);
        assertEquals("FORBIDDEN", problem.code);
        assertEquals(0, db.materialInserts);
    }

    @Test
    @DisplayName("创建 C3：教师创建班级材料默认对班级可见、归属班级并记录审计")
    void teacherClassMaterialDefaultsToClassVisibility() {
        login("teacher", "TEACHER");

        var result = materials.create(Map.of("title", "班级材料", "content", "正文", "classId", CLASS_ID));

        assertEquals(db.materialId, result.get("id"));
        assertEquals("TEACHER_CLASS", db.materialSourceType);
        assertEquals("CLASS", db.materialVisibility);
        assertEquals(null, db.materialOwnerId);
        assertEquals(CLASS_ID, db.materialClassId);
        assertEquals(false, db.materialClassShared);
        assertEquals(1, db.audits);
    }

    @Test
    @DisplayName("创建 C4：班级材料必须对班级可见 → 400")
    void teacherMustUseClassVisibility() {
        login("teacher", "TEACHER");
        ApiProblem problem = assertThrows(ApiProblem.class, () -> materials.create(
            Map.of("title", "x", "content", "y", "classId", CLASS_ID, "visibility", "OWNER_AND_TEACHERS")));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("创建 C5：学生共享到班级须先加入/选择班级 → 400")
    void learnerClassVisibilityRequiresClass() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> materials.create(
            Map.of("title", "x", "content", "y", "visibility", "CLASS")));
        assertEquals(400, problem.status);
    }

    // ─── 版本 createVersion / next：更新创建新版本、不覆盖历史 ───

    private void seedVersionOne() {
        db.sourceType = "STUDENT_PERSONAL";
        db.state = "ACTIVE";
        db.currentVersionId = VERSION;
        db.currentVersionNo = 1;
        db.title = "旧标题";
        db.content = "旧内容";
        db.courseId = COURSE;
        db.course = "未分类";
        db.mode = "MANUAL";
        db.status = "READY";
        db.points.clear();
        db.points.add(Map.of("id", "p1", "versionId", VERSION, "pointText", "原知识点", "positionNo", 1, "origin", "MANUAL"));
    }

    @Test
    @DisplayName("版本 N1：更新追加新版本号、替换当前版本指针、保留历史版本")
    void createVersionAppendsNewVersionAndKeepsHistory() {
        seedVersionOne();

        var result = materials.createVersion(MATERIAL, Map.of(
            "expectedVersionId", VERSION, "title", "新标题", "course", "未分类",
            "content", "新内容", "parseMode", "MANUAL", "points", List.of("新知识点")));

        assertEquals(1, db.versionInserts, "只应新增一个版本，不覆盖旧版本");
        assertEquals(2, db.insertedVersionNo);
        assertEquals("新标题", db.title);
        assertEquals(2, db.currentVersionNo);
        assertEquals(List.of("新知识点"), pointsOf(db.currentVersionId), "新版本应携带新知识点");
        assertEquals(List.of("原知识点"), pointsOf(VERSION), "历史版本的知识点应原样保留");
    }

    @Test
    @DisplayName("版本 N2：内容未变化且带预期版本号 → 幂等短路，不产生新版本")
    void unchangedReplayShortCircuitsWithoutNewVersion() {
        seedVersionOne();

        var result = materials.createVersion(MATERIAL, Map.of(
            "expectedVersionId", VERSION, "title", "旧标题", "course", "未分类",
            "content", "旧内容", "parseMode", "MANUAL", "points", List.of("原知识点")));

        assertEquals(0, db.versionInserts, "未变化的更新不应新增版本");
        assertEquals("旧标题", result.get("title"));
        assertEquals(List.of("原知识点"), result.get("points"));
    }

    @Test
    @DisplayName("版本 N3：预期版本号过期 → 409 VERSION_CONFLICT")
    void staleExpectedVersionConflicts() {
        seedVersionOne();

        ApiProblem problem = assertThrows(ApiProblem.class, () -> materials.createVersion(MATERIAL, Map.of(
            "expectedVersionId", "99999999-9999-4999-8999-999999999999", "title", "新标题", "content", "新内容")));

        assertEquals(409, problem.status);
        assertEquals("VERSION_CONFLICT", problem.code);
        assertEquals(0, db.versionInserts);
    }

    @Test
    @DisplayName("版本 V1：versions 按版本号倒序列出完整历史")
    void versionsListsHistoryDescending() {
        seedVersionOne();
        db.historyVersions.clear();
        db.historyVersions.add(versionRow("55555555-5555-4555-8555-555555555555", 2, "新标题"));
        db.historyVersions.add(versionRow(VERSION, 1, "旧标题"));

        List<?> versions = (List<?>) materials.versions(MATERIAL);

        assertEquals(2, versions.size());
        assertEquals(2, ((Map<?, ?>) versions.get(0)).get("version"));
        assertEquals(1, ((Map<?, ?>) versions.get(1)).get("version"));
    }

    private Map<String, Object> versionRow(String versionId, int no, String title) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", MATERIAL);
        row.put("versionId", versionId);
        row.put("versionNo", no);
        row.put("version", no);
        row.put("title", title);
        row.put("materialState", "ACTIVE");
        row.put("archived", false);
        return row;
    }

    private List<String> pointsOf(String versionId) {
        return db.points.stream().filter(p -> versionId.equals(p.get("versionId")))
            .map(p -> (String) p.get("pointText")).toList();
    }

    // ─── 管理 metadata：个人材料共享到班级 ───

    @Test
    @DisplayName("管理 M1：个人材料共享到班级 → 写入 class_shared 与 context_class_id")
    void metadataSharesPersonalMaterialToClass() {
        seedVersionOne();
        selectClass(CLASS_ID);

        materials.metadata(MATERIAL, Map.of("visibility", "CLASS"));

        assertEquals(true, db.classShared);
        assertEquals(CLASS_ID, db.contextClassId);
    }

    private static final class MemoryStore extends Store {
        String sourceType, state = "ACTIVE", mode, status, course, courseId;
        String currentVersionId, title, content, materialId;
        int currentVersionNo = 1, materialInserts, versionInserts, insertedVersionNo, audits;
        String materialSourceType, materialVisibility, contextClassId;
        Object materialOwnerId, materialClassId;
        Boolean materialClassShared, classShared;
        final List<Map<String, Object>> points = new ArrayList<>();
        final List<Map<String, Object>> historyVersions = new ArrayList<>();
        MemoryStore() { super(null, null); }

        @Override public Map<String, Object> row(String sql, Object... args) {
            if (sql.contains("FROM material WHERE id=? FOR UPDATE")) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("uploader_id", "owner");
                row.put("class_id", null);
                row.put("source_type", sourceType == null ? "STUDENT_PERSONAL" : sourceType);
                row.put("state", state);
                return row;
            }
            if (sql.contains("FROM material m JOIN material_version v")) return readableRow();
            if (sql.contains("FROM course WHERE course_no=?")) return Map.of("id", courseId == null ? COURSE : courseId);
            if (sql.contains("FROM course WHERE id=? AND status='ACTIVE'")) return Map.of("id", args[0]);
            throw new AssertionError("Unexpected row query: " + sql);
        }

        private Map<String, Object> readableRow() {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", MATERIAL);
            row.put("classId", null);
            row.put("ownerId", "owner");
            row.put("sourceType", sourceType == null ? "STUDENT_PERSONAL" : sourceType);
            row.put("visibility", "PRIVATE");
            row.put("materialState", state);
            row.put("currentVersionId", currentVersionId);
            row.put("archived", "ARCHIVED".equals(state));
            row.put("ownerDisplayName", "owner");
            row.put("versionId", currentVersionId);
            row.put("versionNo", currentVersionNo);
            row.put("version", currentVersionNo);
            row.put("title", title);
            row.put("courseId", courseId);
            row.put("course", course);
            row.put("courseNo", "COURSE-NO");
            row.put("content", content);
            row.put("parseMode", mode);
            row.put("parseStatus", status);
            return row;
        }

        @Override public List<Map<String, Object>> list(String sql, Object... args) {
            if (sql.contains("FROM knowledge_point")) {
                String versionId = (String) args[0];
                return points.stream().filter(p -> versionId.equals(p.get("versionId"))).toList();
            }
            if (sql.contains("ORDER BY v.version_no DESC")) return List.copyOf(historyVersions);
            return List.of();
        }

        @Override public int run(String sql, Object... args) {
            if (sql.contains("INSERT INTO material(")) {
                materialInserts++;
                materialId = (String) args[0];
                materialOwnerId = args[2];
                materialClassId = args[3];
                materialSourceType = (String) args[7];
                materialVisibility = (String) args[8];
                materialClassShared = (Boolean) args[9];
                return 1;
            }
            if (sql.contains("INSERT INTO material_version")) {
                versionInserts++;
                insertedVersionNo = (Integer) args[2];
                currentVersionId = (String) args[0];
                currentVersionNo = (Integer) args[2];
                title = (String) args[3];
                mode = (String) args[6];
                status = (String) args[7];
                return 1;
            }
            if (sql.contains("INSERT INTO knowledge_point")) {
                points.add(Map.of("id", args[0], "versionId", args[1], "pointText", args[2], "positionNo", args[3], "origin", args[4]));
                return 1;
            }
            if (sql.contains("UPDATE material SET current_version_id")) {
                currentVersionId = (String) args[0];
                title = (String) args[1];
                courseId = (String) args[2];
                return 1;
            }
            if (sql.contains("UPDATE material SET class_shared")) {
                classShared = (Boolean) args[0];
                contextClassId = (String) args[1];
                return 1;
            }
            if (sql.contains("UPDATE material SET state=?")) {
                state = (String) args[0];
                return 1;
            }
            if (sql.contains("INSERT INTO audit")) {
                audits++;
                return 1;
            }
            return 1;
        }
    }
}
