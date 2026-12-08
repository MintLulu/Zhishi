package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.ApiSupport;
import cn.zhishi.common.Store;
import cn.zhishi.material.LocalKnowledgePointParser;
import java.util.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;

class CourseSelectionTest {
    private static final String EXISTING_COURSE_ID = "11111111-1111-4111-8111-111111111111";
    private static final String ARCHIVED_COURSE_ID = "22222222-2222-4222-8222-222222222222";
    private final CourseStore db = new CourseStore();
    private final ClassScope scope = new ClassScope(db) {
        @Override public boolean permits(CurrentUser user, String id) { return true; }
    };
    private final Materials materials = new Materials(db, scope, new LocalKnowledgePointParser()) {
        @Override public Map<String,Object> detail(String id) {
            return Map.of("id", id, "courseId", db.versionCourseId, "courseNo", "course-no-1");
        }
    };

    @BeforeEach void login() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser("student-1", "STUDENT", "ACTIVE", false), null, List.of()));
    }

    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    @Test void selectingExistingCourseUsesIdForMaterialAndFirstVersion() {
        materials.create(Map.of("title", "材料", "content", "正文", "courseId", EXISTING_COURSE_ID));

        assertEquals(EXISTING_COURSE_ID, db.materialCourseId);
        assertEquals(EXISTING_COURSE_ID, db.versionCourseId);
        assertEquals(0, db.courseInserts);
    }

    @Test void enteringCourseNameAlwaysCreatesDistinctCourseWithCourseNumber() {
        materials.create(Map.of("title", "材料", "content", "正文", "courseName", "同名课程"));
        materials.create(Map.of("title", "另一份材料", "content", "正文", "courseName", "同名课程"));

        assertEquals(2, db.courseInserts);
        assertNotNull(db.createdCourseId);
        assertNotNull(db.createdCourseNo);
        assertEquals(32, db.createdCourseNo.length());
        assertEquals("同名课程", db.createdCourseName);
        assertEquals(2, db.createdCourseIds.size());
        assertEquals(2, db.createdCourseNumbers.size());
        assertEquals(db.createdCourseId, db.materialCourseId);
        assertEquals(db.createdCourseId, db.versionCourseId);
    }

    @Test void creatingNewVersionPreservesTheMaterialCourseId() {
        materials.create(Map.of("title", "材料", "content", "正文", "courseName", "同名课程"));
        String selectedCourseId=db.createdCourseId;
        db.readCourseId=selectedCourseId;
        db.currentMaterialId=db.materialId;

        materials.createVersion(db.materialId,Map.of("title", "材料新版", "content", "新正文"));

        assertEquals(selectedCourseId,db.versionCourseId);
        assertEquals(1,db.courseInserts,"a version update must not create or resolve another course");
    }

    @Test void courseIdAndCourseNameAreMutuallyExclusive() {
        var problem=assertThrows(ApiProblem.class, () -> materials.create(Map.of(
            "title", "材料", "content", "正文", "courseId", EXISTING_COURSE_ID, "courseName", "新课程")));
        assertEquals(400,problem.status);
        assertEquals(0, db.courseInserts);
        assertEquals(0, db.materialInserts);
    }

    @Test void archivedOrUnknownCourseCannotBeSelected() {
        var problem=assertThrows(ApiProblem.class, () -> materials.create(Map.of(
            "title", "材料", "content", "正文", "courseId", ARCHIVED_COURSE_ID)));
        assertEquals(404, problem.status);
        assertEquals(0, db.materialInserts);
    }

    @Test void legacyCourseFieldStillCreatesMaterial() {
        materials.create(Map.of("title", "材料", "content", "正文", "course", "旧字段课程"));

        assertEquals(1, db.courseInserts);
        assertEquals("旧字段课程", db.createdCourseName);
    }

    @Test void activeCourseListReturnsOnlySelectionFields() {
        var catalogDb = new CatalogStore();
        var rows = new Courses(catalogDb).list();

        assertEquals(List.of(Map.of("id", "course-1", "name", "数学", "courseNo", "MATH-001")), rows);
        assertTrue(catalogDb.query.contains("WHERE status='ACTIVE'"));
        assertTrue(catalogDb.query.contains("course_no AS courseNo"));
    }

    private static final class CourseStore extends Store {
        int courseInserts, materialInserts;
        String createdCourseId, createdCourseNo, createdCourseName;
        String materialId, materialCourseId, versionCourseId, currentMaterialId, currentVersionId, readCourseId;
        final Set<String> createdCourseIds = new HashSet<>(), createdCourseNumbers = new HashSet<>();

        CourseStore() { super(null, null); }

        @Override public List<Map<String,Object>> list(String sql, Object... args) {
            if (sql.contains("FROM knowledge_point")) return List.of();
            throw new AssertionError("Unexpected list query: " + sql);
        }

        @Override public Map<String,Object> row(String sql, Object... args) {
            if (sql.startsWith("SELECT created_by AS uploader_id"))
                return Map.of("uploader_id", "student-1", "class_id", "class-1", "source_type", "STUDENT_PERSONAL", "state", "ACTIVE");
            if (sql.contains("FROM material m JOIN material_version v")) {
                var row=new HashMap<String,Object>();
                row.put("id", currentMaterialId);
                row.put("ownerId", "student-1");
                row.put("sourceType", "STUDENT_PERSONAL");
                row.put("visibility", "PRIVATE");
                row.put("materialState", "ACTIVE");
                row.put("versionId", currentVersionId);
                row.put("versionNo", 1);
                row.put("courseId", readCourseId);
                row.put("course", "同名课程");
                row.put("title", "材料");
                row.put("content", "正文");
                return row;
            }
            if (sql.contains("FROM course") && sql.contains("status='ACTIVE'")) {
                if (!EXISTING_COURSE_ID.equals(args[0])) throw ApiSupport.notFound();
                return Map.of("id", EXISTING_COURSE_ID, "name", "Existing", "courseNo", "E-001");
            }
            if (sql.contains("FROM course WHERE course_no=?")) return Map.of("id", createdCourseId);
            throw new AssertionError("Unexpected row query: " + sql);
        }

        @Override public int run(String sql, Object... args) {
            if (sql.startsWith("INSERT INTO course")) {
                courseInserts++;
                createdCourseId = (String)args[0];
                createdCourseNo = (String)args[1];
                createdCourseName = (String)args[2];
                createdCourseIds.add(createdCourseId);
                createdCourseNumbers.add(createdCourseNo);
            } else if (sql.startsWith("INSERT INTO material(")) {
                materialInserts++;
                materialId=(String)args[0];
                materialCourseId = (String)args[5];
            } else if (sql.contains("INSERT INTO material_version")) {
                versionCourseId = (String)args[9];
                currentVersionId=(String)args[0];
            }
            return 1;
        }
    }

    private static final class CatalogStore extends Store {
        String query;
        CatalogStore() { super(null, null); }
        @Override public List<Map<String,Object>> list(String sql, Object... args) {
            query=sql;
            return List.of(Map.of("id", "course-1", "name", "数学", "courseNo", "MATH-001"));
        }
    }
}
