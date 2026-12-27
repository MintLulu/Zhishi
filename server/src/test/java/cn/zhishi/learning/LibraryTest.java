package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.account.Security;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import cn.zhishi.core.Api;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 个人知识库（{@link Library}）白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>依据需求「个人知识库用于学生管理自己的课程、章节、学习材料、学习笔记和知识卡片」，对
 * {@link Library} 的课程、章节、材料关联、笔记、卡片五组能力逐条独立路径编写用例：
 * 学生可创建 / 编辑 / 删除笔记与知识卡片；课程支持归档、恢复与删除；删除课程时按「材料归属」
 * （{@code lm.source='CREATED'} 且 {@code source_type='STUDENT_PERSONAL'}）与「其他章节引用」
 * （{@code NOT EXISTS (library_materials)}，依赖外键 {@code ON DELETE CASCADE}）决定相关材料的去留。
 *
 * <p>约定：每个可能改变控制流的「判定点」计为一个判定节点，故 {@code V(G) = 判定节点数 + 1}；
 * 底层 {@code Api.str}/{@code Api.text} 的字段长度 / 空白 / 类型细分视为一个校验点（由
 * {@code Api} 自身与其它模块用例覆盖），这里只把「字段校验」当作一个判定节点。
 *
 * <pre>
 * 方法              V(G)  独立路径                     测试用例
 * courses            1  L1                           coursesListsByArchivedState
 * createCourse       3  C1..C3                       createCourseInsertsNewCourse、createCourseReplaysIdempotently、
 *                                                   createCourseRejectsChangedReplay（+ invalid id）
 * details            2  V1..V2                       detailsGroupsChaptersMaterialsNotesCards、detailsRejectsMissingCourse
 * updateCourse       1  U1                           updateCourseChangesTitleAndDescription
 * archiveCourse      2  A1..A2                       archiveCourseSetsArchived、archiveCourseRejectsMissingFlag
 * deleteCourse       3  D1..D3                       deleteCourseRequiresArchiveFirst、deleteCourseMarksOrphanCreatedMaterialDeleted、
 *                                                   deleteCourseKeepsMaterialReferencedByAnotherChapter（+ 非自建材料不删）
 * addChapter         3  H1..H3                       addChapterInsertsNewChapter、addChapterReplaysIdempotently、
 *                                                   addChapterRejectsChangedReplay（+ 归档课程拒绝）
 * updateChapter      1  H4                           updateChapterChangesTitle
 * archiveChapter     2  H5..H6                       archiveChapterSetsArchived、archiveChapterRejectsMissingFlag
 * importMaterial     5  I1..I5                       importMaterialCreatesAndLinks、importMaterialRecordsRequestForIdempotency、
 *                                                   importMaterialReplaysMatchedRequest、importMaterialRejectsDifferentChapter、
 *                                                   importMaterialRejectsChangedSignature
 * attach             2  M1..M2                       attachLinksAccessibleMaterial、attachRejectsInaccessibleMaterial
 * detach             1  M3                           detachRemovesLink
 * note (add/edit)    2  N1..N2                       addNoteCreatesNote、editNoteUpdatesNote（+ 空白标题校验）
 * removeNote         1  N3                           removeNoteDeletesNote
 * addCard            3  K1..K3                       addCardCreatesCard、addCardReplaysIdempotently、addCardRejectsChangedReplay
 * card (edit)        1  K4                           editCardUpdatesCard（+ 空白问题校验）
 * removeCard         1  K5                           removeCardDeletesCard
 * </pre>
 */
class LibraryTest {
    private static final String OWNER = "00000000-0000-4000-8000-000000000001";
    private static final String COURSE = "11111111-1111-4111-8111-111111111111";
    private static final String OTHER_COURSE = "11111111-1111-4111-8111-111111111112";
    private static final String CHAPTER = "22222222-2222-4222-8222-222222222222";
    private static final String OTHER_CHAPTER = "22222222-2222-4222-8222-222222222223";
    private static final String NOTE = "33333333-3333-4333-8333-333333333333";
    private static final String CARD = "44444444-4444-4444-8444-444444444444";
    private static final String MATERIAL = "55555555-5555-4555-8555-555555555555";
    private static final String MATERIAL2 = "55555555-5555-4555-8555-555555555556";
    private static final String VERSION = "66666666-6666-4666-8666-666666666666";
    private static final String REQUEST = "77777777-7777-4777-8777-777777777777";
    private static final String CREATED_MATERIAL = "88888888-8888-4888-8888-888888888888";

    private final MemoryStore db = new MemoryStore();
    private boolean accessible = true;
    private final Materials materials = new Materials(db, new ClassScope(db), null) {
        @Override public Map<String, Object> create(Map<String, Object> input) {
            return Map.of("id", CREATED_MATERIAL, "title", Objects.toString(input.get("title"), ""));
        }
        @Override public Map<String, Object> detail(String id) {
            return Map.of("id", id, "title", "材料");
        }
        @Override public boolean accessible(String versionId) { return accessible; }
    };
    private final Library library = new Library(db, materials);

    @BeforeEach void login() { login(OWNER); }
    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    private void login(String id) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, "STUDENT", "ACTIVE", false), null, List.of()));
    }

    // ─── 课程 courses：V(G)=1 ───

    @Test
    @DisplayName("课程 L1：按归档状态过滤列出本人课程")
    void coursesListsByArchivedState() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.courses.put(OTHER_COURSE, course(OTHER_COURSE, OWNER, "归档课程", true));

        List<?> active = (List<?>) library.courses(false);
        List<?> archived = (List<?>) library.courses(true);

        assertEquals(1, active.size());
        assertEquals("课程", ((Map<?, ?>) active.get(0)).get("title"));
        assertEquals(false, ((Map<?, ?>) active.get(0)).get("archived"));
        assertEquals(1, archived.size());
        assertEquals(true, ((Map<?, ?>) archived.get(0)).get("archived"));
    }

    // ─── 创建课程 createCourse：V(G)=3（无 id / 重放一致 / 重放不一致） ───

    @Test
    @DisplayName("课程 C1：无 id 新建课程并落库")
    void createCourseInsertsNewCourse() {
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) library.createCourse(Map.of("title", "课程", "description", "说明"));

        assertEquals("课程", result.get("title"));
        assertEquals(false, result.get("archived"));
        assertEquals(1, db.courses.size());
        assertNotNull(db.courses.get(result.get("id")));
    }

    @Test
    @DisplayName("课程：携带未使用过的 client id → 首次创建（幂等重放未命中）")
    void createCourseInsertsWithClientId() {
        Map<?, ?> result = (Map<?, ?>) library.createCourse(Map.of("id", COURSE, "title", "课程", "description", "说明"));

        assertEquals(COURSE, result.get("id"));
        assertEquals("课程", db.courses.get(COURSE).get("title"));
    }

    @Test
    @DisplayName("课程 C2：携带相同 id 与内容重放 → 返回同一课程不重复插入")
    void createCourseReplaysIdempotently() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));

        Map<?, ?> result = (Map<?, ?>) library.createCourse(Map.of("id", COURSE, "title", "课程", "description", ""));

        assertEquals(COURSE, result.get("id"));
        assertEquals(1, db.courses.size());
    }

    @Test
    @DisplayName("课程 C3：携带相同 id 但内容不同 → 409 CONFLICT")
    void createCourseRejectsChangedReplay() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> library.createCourse(Map.of("id", COURSE, "title", "其他", "description", "")));

        assertEquals(409, problem.status);
        assertEquals("课程", db.courses.get(COURSE).get("title"));
    }

    @Test
    @DisplayName("课程 C4：非法 id → 400 VALIDATION_ERROR")
    void createCourseRejectsInvalidId() {
        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> library.createCourse(Map.of("id", "invalid", "title", "课程")));
        assertEquals(400, problem.status);
    }

    // ─── 课程详情 details：V(G)=2（存在 / 不存在） ───

    @Test
    @DisplayName("详情 V1：聚合章节/材料/笔记/卡片，失效材料保留为占位")
    void detailsGroupsChaptersMaterialsNotesCards() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        db.materials.put(MATERIAL, material(MATERIAL, OWNER, "STUDENT_PERSONAL", "ACTIVE"));
        db.materials.put(MATERIAL2, material(MATERIAL2, OWNER, "STUDENT_PERSONAL", "DELETED"));
        link(CHAPTER, MATERIAL, "CREATED");
        link(CHAPTER, MATERIAL2, "CREATED");
        entry(NOTE, CHAPTER, "NOTE", "笔记", "内容");
        entry(CARD, CHAPTER, "CARD", "问题", "答案");

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) library.details(COURSE);

        assertEquals(COURSE, result.get("id"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> chapters = (List<Map<String, Object>>) result.get("chapters");
        assertEquals(1, chapters.size());
        Map<String, Object> ch = chapters.get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> materials = (List<Map<String, Object>>) ch.get("materials");
        assertEquals(2, materials.size());
        Map<String, Object> available = materials.stream().filter(m -> MATERIAL.equals(m.get("id"))).findFirst().orElseThrow();
        assertEquals(true, available.get("available"));
        assertEquals("CREATED", available.get("source"));
        Map<String, Object> unavailable = materials.stream().filter(m -> MATERIAL2.equals(m.get("id"))).findFirst().orElseThrow();
        assertEquals(false, unavailable.get("available"));
        assertEquals(Set.of("id", "available"), unavailable.keySet(), "失效材料只保留移除关联所需的 id 与可用状态");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> notes = (List<Map<String, Object>>) ch.get("notes");
        assertEquals(1, notes.size());
        assertEquals("笔记", notes.get(0).get("title"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> cards = (List<Map<String, Object>>) ch.get("cards");
        assertEquals(1, cards.size());
        assertEquals("问题", cards.get(0).get("question"));
    }

    @Test
    @DisplayName("详情 V2：课程不存在 → 404")
    void detailsRejectsMissingCourse() {
        Api.Problem problem = assertThrows(Api.Problem.class, () -> library.details(COURSE));
        assertEquals(404, problem.status);
    }

    // ─── 修改/归档/恢复课程 ───

    @Test
    @DisplayName("课程 U1：更新标题与描述")
    void updateCourseChangesTitleAndDescription() {
        db.courses.put(COURSE, course(COURSE, OWNER, "旧标题", false));

        Map<?, ?> result = (Map<?, ?>) library.updateCourse(COURSE, Map.of("title", "新标题", "description", "新说明"));

        assertEquals("新标题", result.get("title"));
        assertEquals("新标题", db.courses.get(COURSE).get("title"));
        assertEquals("新说明", db.courses.get(COURSE).get("description"));
    }

    @Test
    @DisplayName("课程 A1：归档（archived=true）与恢复（archived=false）")
    void archiveCourseSetsArchived() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));

        library.archiveCourse(COURSE, Map.of("archived", true));
        assertEquals(true, db.courses.get(COURSE).get("archived"));

        library.archiveCourse(COURSE, Map.of("archived", false));
        assertEquals(false, db.courses.get(COURSE).get("archived"));
    }

    @Test
    @DisplayName("课程 A2：未提供 archived → 400")
    void archiveCourseRejectsMissingFlag() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));

        Api.Problem problem = assertThrows(Api.Problem.class, () -> library.archiveCourse(COURSE, Map.of()));
        assertEquals(400, problem.status);
    }

    // ─── 删除课程 deleteCourse：V(G)=3（未归档 / 孤材料删除 / 仍被引用保留） ───

    @Test
    @DisplayName("删除 D1：未归档课程拒绝删除 → 409")
    void deleteCourseRequiresArchiveFirst() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));

        Api.Problem problem = assertThrows(Api.Problem.class, () -> library.deleteCourse(COURSE));

        assertEquals(409, problem.status);
        assertEquals("CONFLICT", problem.code);
        assertNotNull(db.courses.get(COURSE), "课程应保留");
    }

    @Test
    @DisplayName("删除 D2：删除已归档课程，仅本课程引用的自建材料标记删除")
    void deleteCourseMarksOrphanCreatedMaterialDeleted() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", true));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        db.materials.put(MATERIAL, material(MATERIAL, OWNER, "STUDENT_PERSONAL", "ACTIVE"));
        link(CHAPTER, MATERIAL, "CREATED");

        library.deleteCourse(COURSE);

        assertNull(db.courses.get(COURSE));
        assertTrue(db.chapters.isEmpty(), "级联删除章节");
        assertTrue(db.links.isEmpty(), "级联删除材料关联");
        assertEquals("DELETED", db.materials.get(MATERIAL).get("state"));
        assertTrue(db.learningTasksNulled, "学习任务应解除课程绑定");
    }

    @Test
    @DisplayName("删除 D3：自建材料仍被其他章节引用 → 不删除")
    void deleteCourseKeepsMaterialReferencedByAnotherChapter() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", true));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        db.courses.put(OTHER_COURSE, course(OTHER_COURSE, OWNER, "其他课程", false));
        db.chapters.put(OTHER_CHAPTER, chapter(OTHER_CHAPTER, OTHER_COURSE, "其他章节", false));
        db.materials.put(MATERIAL, material(MATERIAL, OWNER, "STUDENT_PERSONAL", "ACTIVE"));
        link(CHAPTER, MATERIAL, "CREATED");
        link(OTHER_CHAPTER, MATERIAL, "LINKED");

        library.deleteCourse(COURSE);

        assertEquals("ACTIVE", db.materials.get(MATERIAL).get("state"), "被其他章节引用的材料应保留");
    }

    @Test
    @DisplayName("删除 D4：仅关联（非自建）的材料不删除")
    void deleteCourseKeepsLinkedNonCreatedMaterial() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", true));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        db.materials.put(MATERIAL, material(MATERIAL, OWNER, "STUDENT_PERSONAL", "ACTIVE"));
        link(CHAPTER, MATERIAL, "LINKED");

        library.deleteCourse(COURSE);

        assertEquals("ACTIVE", db.materials.get(MATERIAL).get("state"), "LINKED 关联的材料不属于课程自建");
    }

    // ─── 章节 addChapter：V(G)=3 ───

    @Test
    @DisplayName("章节 H1：新建章节")
    void addChapterInsertsNewChapter() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));

        Map<?, ?> result = (Map<?, ?>) library.addChapter(COURSE, Map.of("title", "章节"));

        assertEquals(false, result.get("archived"));
        assertEquals(1, db.chapters.size());
        String chapterId = (String) result.get("id");
        assertEquals(COURSE, db.chapters.get(chapterId).get("course_id"));
    }

    @Test
    @DisplayName("章节：携带未使用过的 client id → 首次创建（幂等重放未命中）")
    void addChapterInsertsWithClientId() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));

        Map<?, ?> result = (Map<?, ?>) library.addChapter(COURSE, Map.of("id", CHAPTER, "title", "章节"));

        assertEquals(CHAPTER, result.get("id"));
        assertEquals("章节", db.chapters.get(CHAPTER).get("title"));
    }

    @Test
    @DisplayName("章节 H2：携带相同 id 与内容重放 → 幂等")
    void addChapterReplaysIdempotently() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));

        Map<?, ?> result = (Map<?, ?>) library.addChapter(COURSE, Map.of("id", CHAPTER, "title", "章节"));

        assertEquals(CHAPTER, result.get("id"));
        assertEquals(1, db.chapters.size());
    }

    @Test
    @DisplayName("章节 H3：携带相同 id 但内容不同 → 409")
    void addChapterRejectsChangedReplay() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> library.addChapter(COURSE, Map.of("id", CHAPTER, "title", "其他")));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("章节 H4：归档课程拒绝新增章节 → 404")
    void addChapterRejectsArchivedCourse() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", true));

        Api.Problem problem = assertThrows(Api.Problem.class, () -> library.addChapter(COURSE, Map.of("title", "章节")));

        assertEquals(404, problem.status);
        assertTrue(db.chapters.isEmpty());
    }

    @Test
    @DisplayName("章节 H5：更新章节标题")
    void updateChapterChangesTitle() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "旧章节", false));

        Map<?, ?> result = (Map<?, ?>) library.updateChapter(CHAPTER, Map.of("title", "新章节"));

        assertEquals("新章节", result.get("title"));
        assertEquals("新章节", db.chapters.get(CHAPTER).get("title"));
    }

    @Test
    @DisplayName("章节 H6：归档与恢复章节")
    void archiveChapterSetsArchived() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));

        library.archiveChapter(CHAPTER, Map.of("archived", true));
        assertEquals(true, db.chapters.get(CHAPTER).get("archived"));

        library.archiveChapter(CHAPTER, Map.of("archived", false));
        assertEquals(false, db.chapters.get(CHAPTER).get("archived"));
    }

    @Test
    @DisplayName("章节 H7：未提供 archived → 400")
    void archiveChapterRejectsMissingFlag() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));

        Api.Problem problem = assertThrows(Api.Problem.class, () -> library.archiveChapter(CHAPTER, Map.of()));
        assertEquals(400, problem.status);
    }

    // ─── 导入材料 importMaterial：V(G)=5 ───

    @Test
    @DisplayName("导入 I1：无 requestId → 创建材料并关联到章节")
    void importMaterialCreatesAndLinks() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));

        Map<?, ?> result = (Map<?, ?>) library.importMaterial(CHAPTER, Map.of("title", "材料", "content", "内容"));

        assertEquals(CREATED_MATERIAL, result.get("id"));
        assertEquals(1, db.links.size());
        assertEquals(CREATED_MATERIAL, db.links.get(0).get("material_id"));
        assertEquals("CREATED", db.links.get(0).get("source"));
        assertTrue(db.imports.isEmpty());
    }

    @Test
    @DisplayName("导入 I2：带 requestId 首次导入 → 记录幂等指纹")
    void importMaterialRecordsRequestForIdempotency() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        Map<String, Object> input = Map.of("requestId", REQUEST, "title", "材料", "content", "内容");

        library.importMaterial(CHAPTER, input);

        assertEquals(1, db.imports.size());
        assertEquals(REQUEST, db.imports.get(0).get("request_id"));
        assertEquals(CHAPTER, db.imports.get(0).get("chapter_id"));
        assertEquals(importSignature(input), db.imports.get(0).get("request_digest"));
    }

    @Test
    @DisplayName("导入 I3：requestId 重放且内容一致 → 返回已创建的原材料")
    void importMaterialReplaysMatchedRequest() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        Map<String, Object> input = Map.of("requestId", REQUEST, "title", "材料", "content", "内容");
        db.imports.add(importRow(OWNER, REQUEST, CHAPTER, CREATED_MATERIAL, importSignature(input)));

        Map<?, ?> result = (Map<?, ?>) library.importMaterial(CHAPTER, input);

        assertEquals(CREATED_MATERIAL, result.get("id"));
        assertEquals(1, db.imports.size(), "不应重复记录");
        assertTrue(db.links.isEmpty(), "不应重复关联");
    }

    @Test
    @DisplayName("导入 I4：requestId 用于其他章节 → 409")
    void importMaterialRejectsDifferentChapter() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        db.imports.add(importRow(OWNER, REQUEST, OTHER_CHAPTER, CREATED_MATERIAL, "digest"));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> library.importMaterial(CHAPTER, Map.of("requestId", REQUEST, "title", "材料", "content", "内容")));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("导入 I5：requestId 重放但内容变化 → 409")
    void importMaterialRejectsChangedSignature() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        db.imports.add(importRow(OWNER, REQUEST, CHAPTER, CREATED_MATERIAL, "mismatch"));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> library.importMaterial(CHAPTER, Map.of("requestId", REQUEST, "title", "新材料", "content", "新内容")));

        assertEquals(409, problem.status);
    }

    // ─── 关联/取消关联班级材料 attach / detach ───

    @Test
    @DisplayName("关联 M1：有权访问的班级材料可关联进个人章节")
    void attachLinksAccessibleMaterial() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        db.materials.put(MATERIAL, material(MATERIAL, "teacher", "TEACHER_CLASS", "ACTIVE"));
        accessible = true;

        library.attach(CHAPTER, MATERIAL);

        assertEquals(1, db.links.size());
        assertEquals(MATERIAL, db.links.get(0).get("material_id"));
        assertEquals("LINKED", db.links.get(0).get("source"));
    }

    @Test
    @DisplayName("关联 M2：无权访问的材料拒绝关联 → 404")
    void attachRejectsInaccessibleMaterial() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        db.materials.put(MATERIAL, material(MATERIAL, "teacher", "TEACHER_CLASS", "ACTIVE"));
        accessible = false;

        Api.Problem problem = assertThrows(Api.Problem.class, () -> library.attach(CHAPTER, MATERIAL));

        assertEquals(404, problem.status);
        assertTrue(db.links.isEmpty());
    }

    @Test
    @DisplayName("关联 M3：取消材料关联")
    void detachRemovesLink() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        link(CHAPTER, MATERIAL, "LINKED");

        library.detach(CHAPTER, MATERIAL);

        assertTrue(db.links.isEmpty());
    }

    // ─── 笔记 note：V(G)=2（新建 / 编辑） ───

    @Test
    @DisplayName("笔记 N1：新建笔记")
    void addNoteCreatesNote() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));

        Map<?, ?> result = (Map<?, ?>) library.addNote(CHAPTER, Map.of("title", "笔记", "body", "内容"));

        assertEquals("笔记", result.get("title"));
        assertEquals(1, db.entries.size());
        assertEquals("NOTE", db.entries.get(result.get("id")).get("kind"));
    }

    @Test
    @DisplayName("笔记 N2：编辑笔记")
    void editNoteUpdatesNote() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        entry(NOTE, CHAPTER, "NOTE", "旧标题", "旧内容");

        Map<?, ?> result = (Map<?, ?>) library.editNote(CHAPTER, NOTE, Map.of("title", "新标题", "body", "新内容"));

        assertEquals("新标题", result.get("title"));
        assertEquals("新标题", db.entries.get(NOTE).get("title"));
        assertEquals("新内容", db.entries.get(NOTE).get("body"));
    }

    @Test
    @DisplayName("笔记 N3：空白标题 → 400")
    void addNoteRejectsBlankTitle() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> library.addNote(CHAPTER, Map.of("title", "   ", "body", "内容")));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("笔记 N4：删除笔记")
    void removeNoteDeletesNote() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        entry(NOTE, CHAPTER, "NOTE", "笔记", "内容");

        library.removeNote(CHAPTER, NOTE);

        assertFalse(db.entries.containsKey(NOTE));
    }

    // ─── 卡片 card / addCard：V(G)=3 ───

    @Test
    @DisplayName("卡片 K1：新建卡片")
    void addCardCreatesCard() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));

        Map<?, ?> result = (Map<?, ?>) library.addCard(CHAPTER, Map.of("question", "问题", "answer", "答案"));

        assertEquals("问题", result.get("question"));
        assertEquals(1, db.entries.size());
        assertEquals("CARD", db.entries.get(result.get("id")).get("kind"));
    }

    @Test
    @DisplayName("卡片：携带未使用过的 client id → 首次创建（幂等重放未命中）")
    void addCardInsertsWithClientId() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));

        Map<?, ?> result = (Map<?, ?>) library.addCard(CHAPTER, Map.of("id", CARD, "question", "问题", "answer", "答案"));

        assertEquals(CARD, result.get("id"));
        assertEquals("CARD", db.entries.get(CARD).get("kind"));
    }

    @Test
    @DisplayName("卡片 K2：携带相同 id 与内容重放 → 幂等")
    void addCardReplaysIdempotently() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        entry(CARD, CHAPTER, "CARD", "问题", "答案");

        Map<?, ?> result = (Map<?, ?>) library.addCard(CHAPTER, Map.of("id", CARD, "question", "问题", "answer", "答案"));

        assertEquals(CARD, result.get("id"));
        assertEquals(1, db.entries.size());
    }

    @Test
    @DisplayName("卡片 K3：携带相同 id 但内容不同 → 409")
    void addCardRejectsChangedReplay() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        entry(CARD, CHAPTER, "CARD", "问题", "答案");

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> library.addCard(CHAPTER, Map.of("id", CARD, "question", "问题", "answer", "其他")));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("卡片 K4：编辑卡片")
    void editCardUpdatesCard() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        entry(CARD, CHAPTER, "CARD", "旧问题", "旧答案");

        Map<?, ?> result = (Map<?, ?>) library.editCard(CHAPTER, CARD, Map.of("question", "新问题", "answer", "新答案"));

        assertEquals("新问题", result.get("question"));
        assertEquals("新问题", db.entries.get(CARD).get("title"));
        assertEquals("新答案", db.entries.get(CARD).get("body"));
    }

    @Test
    @DisplayName("卡片 K5：空白问题 → 400")
    void addCardRejectsBlankQuestion() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> library.addCard(CHAPTER, Map.of("question", " ", "answer", "答案")));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("卡片 K6：删除卡片")
    void removeCardDeletesCard() {
        db.courses.put(COURSE, course(COURSE, OWNER, "课程", false));
        db.chapters.put(CHAPTER, chapter(CHAPTER, COURSE, "章节", false));
        entry(CARD, CHAPTER, "CARD", "问题", "答案");

        library.removeCard(CHAPTER, CARD);

        assertFalse(db.entries.containsKey(CARD));
    }

    // ─── helpers ───

    private String importSignature(Map<String, Object> input) {
        return Security.digest(db.json(Arrays.asList(
            input.get("title"), input.get("content"), input.get("points"), input.get("parseMode"),
            input.get("source"), input.get("visibility"), input.get("classId"))));
    }

    private static Map<String, Object> course(String id, String owner, String title, boolean archived) {
        return new LinkedHashMap<>(Map.of("id", id, "owner_id", owner, "title", title, "description", "", "archived", archived));
    }

    private static Map<String, Object> chapter(String id, String courseId, String title, boolean archived) {
        return new LinkedHashMap<>(Map.of("id", id, "course_id", courseId, "title", title, "archived", archived));
    }

    private static Map<String, Object> material(String id, String owner, String sourceType, String state) {
        return new LinkedHashMap<>(Map.of("id", id, "owner_id", owner, "source_type", sourceType, "state", state,
            "current_version_id", VERSION, "title", "材料", "version_no", 1));
    }

    private static Map<String, Object> importRow(String owner, String requestId, String chapterId, String materialId, String digest) {
        return new LinkedHashMap<>(Map.of("owner_id", owner, "request_id", requestId, "chapter_id", chapterId,
            "material_id", materialId, "request_digest", digest));
    }

    private void link(String chapterId, String materialId, String source) {
        Map<String, Object> link = new LinkedHashMap<>();
        link.put("chapter_id", chapterId);
        link.put("material_id", materialId);
        link.put("source", source);
        db.links.add(link);
    }

    private void entry(String id, String chapterId, String kind, String title, String body) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", id);
        entry.put("chapter_id", chapterId);
        entry.put("kind", kind);
        entry.put("title", title);
        entry.put("body", body);
        entry.put("updated_at", "2026-01-01T00:00:00");
        db.entries.put(id, entry);
    }

    private static final class MemoryStore extends Store {
        final Map<String, Map<String, Object>> courses = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> chapters = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> entries = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> materials = new LinkedHashMap<>();
        final List<Map<String, Object>> links = new ArrayList<>();
        final List<Map<String, Object>> imports = new ArrayList<>();
        boolean learningTasksNulled;
        private final ObjectMapper mapper = new ObjectMapper();

        MemoryStore() { super(null, null); }

        @Override public String json(Object value) {
            try { return mapper.writeValueAsString(value); }
            catch (Exception e) { throw new IllegalStateException(e); }
        }

        @Override public Map<String, Object> row(String sql, Object... args) {
            if (sql.contains("FROM library_courses")) {
                Map<String, Object> c = courses.get(args[0]);
                boolean active = sql.contains("AND archived=FALSE");
                if (c == null || !Objects.equals(c.get("owner_id"), args[1]) || (active && Store.bool(c.get("archived"))))
                    throw Api.missing();
                return new LinkedHashMap<>(c);
            }
            if (sql.contains("JOIN library_courses c")) {
                Map<String, Object> ch = chapters.get(args[0]);
                if (ch == null) throw Api.missing();
                Map<String, Object> c = courses.get(ch.get("course_id"));
                boolean active = sql.contains("AND ch.archived=FALSE");
                if (c == null || !Objects.equals(c.get("owner_id"), args[1])
                        || Store.bool(c.get("archived")) || (active && Store.bool(ch.get("archived")))) throw Api.missing();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", ch.get("id"));
                row.put("title", ch.get("title"));
                row.put("courseTitle", c.get("title"));
                return row;
            }
            if (sql.contains("FROM library_chapters WHERE id=?")) {
                Map<String, Object> ch = chapters.get(args[0]);
                if (ch == null) throw Api.missing();
                return new LinkedHashMap<>(ch);
            }
            if (sql.contains("FROM app_user")) return new LinkedHashMap<>(Map.of("id", args[0]));
            if (sql.contains("current_version_id AS versionId")) {
                Map<String, Object> m = materials.get(args[0]);
                if (m == null || !"ACTIVE".equals(m.get("state"))) throw Api.missing();
                return new LinkedHashMap<>(Map.of("versionId", m.get("current_version_id")));
            }
            if (sql.contains("FROM library_entries") && sql.contains("FOR UPDATE")) {
                Map<String, Object> e = entries.get(args[0]);
                if (e == null || !Objects.equals(e.get("chapter_id"), args[1])) throw Api.missing();
                return new LinkedHashMap<>(Map.of("id", e.get("id")));
            }
            if (sql.contains("FROM library_entries")) {
                Map<String, Object> e = entries.get(args[0]);
                if (e == null || !Objects.equals(e.get("chapter_id"), args[1])) throw Api.missing();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", e.get("id"));
                if (sql.contains("question")) { row.put("question", e.get("title")); row.put("answer", e.get("body")); }
                else { row.put("title", e.get("title")); row.put("body", e.get("body")); }
                row.put("updated", e.get("updated_at"));
                return row;
            }
            throw new AssertionError("Unexpected row query: " + sql);
        }

        @Override public Optional<Map<String, Object>> find(String sql, Object... args) {
            if (sql.contains("FROM library_courses")) {
                return Optional.ofNullable(courses.get(args[0])).map(LinkedHashMap::new);
            }
            if (sql.contains("FROM library_chapters")) {
                return Optional.ofNullable(chapters.get(args[0])).map(LinkedHashMap::new);
            }
            if (sql.contains("FROM library_entries")) {
                Map<String, Object> e = entries.get(args[0]);
                if (e == null) return Optional.empty();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", e.get("id"));
                row.put("chapter_id", e.get("chapter_id"));
                if (sql.contains("question")) { row.put("question", e.get("title")); row.put("answer", e.get("body")); }
                else { row.put("title", e.get("title")); row.put("body", e.get("body")); }
                return Optional.of(row);
            }
            if (sql.contains("FROM library_imports")) {
                return imports.stream()
                    .filter(i -> Objects.equals(i.get("owner_id"), args[0]) && Objects.equals(i.get("request_id"), args[1]))
                    .findFirst().map(LinkedHashMap::new);
            }
            return Optional.empty();
        }

        @Override public List<Map<String, Object>> list(String sql, Object... args) {
            if (sql.contains("lm.source='CREATED'")) {
                String courseId = (String) args[0];
                String owner = (String) args[1];
                return links.stream()
                    .filter(l -> "CREATED".equals(l.get("source")))
                    .filter(l -> {
                        Map<String, Object> ch = chapters.get(l.get("chapter_id"));
                        return ch != null && Objects.equals(ch.get("course_id"), courseId);
                    })
                    .filter(l -> {
                        Map<String, Object> m = materials.get(l.get("material_id"));
                        return m != null && Objects.equals(m.get("owner_id"), owner)
                            && "STUDENT_PERSONAL".equals(m.get("source_type"));
                    })
                    .map(l -> new LinkedHashMap<String, Object>(Map.of("id", l.get("material_id"))))
                    .collect(Collectors.toList());
            }
            if (sql.contains("COUNT(DISTINCT m.id)")) {
                String owner = (String) args[0];
                boolean archived = (Boolean) args[1];
                return courses.values().stream()
                    .filter(c -> Objects.equals(c.get("owner_id"), owner) && Store.bool(c.get("archived")) == archived)
                    .map(c -> {
                        Map<String, Object> row = new LinkedHashMap<>(c);
                        row.put("totalMaterials", 0);
                        row.put("practicedMaterials", 0);
                        return row;
                    })
                    .collect(Collectors.toList());
            }
            if (sql.contains("FROM library_materials lm")) {
                String courseId = (String) args[args.length - 1];
                return links.stream()
                    .filter(l -> {
                        Map<String, Object> ch = chapters.get(l.get("chapter_id"));
                        return ch != null && Objects.equals(ch.get("course_id"), courseId);
                    })
                    .map(l -> {
                        Map<String, Object> m = materials.get(l.get("material_id"));
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("chapterId", l.get("chapter_id"));
                        row.put("id", l.get("material_id"));
                        boolean available = m != null && "ACTIVE".equals(m.get("state"));
                        row.put("available", available);
                        if (available) {
                            row.put("title", m.getOrDefault("title", "材料"));
                            row.put("version", m.getOrDefault("version_no", 1));
                            row.put("source", l.get("source"));
                        }
                        return row;
                    })
                    .collect(Collectors.toList());
            }
            if (sql.contains("FROM library_entries")) {
                String kind = sql.contains("'NOTE'") ? "NOTE" : "CARD";
                String courseId = (String) args[0];
                return entries.values().stream()
                    .filter(e -> kind.equals(e.get("kind")))
                    .filter(e -> {
                        Map<String, Object> ch = chapters.get(e.get("chapter_id"));
                        return ch != null && Objects.equals(ch.get("course_id"), courseId);
                    })
                    .map(e -> {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("id", e.get("id"));
                        row.put("chapterId", e.get("chapter_id"));
                        if ("CARD".equals(kind)) { row.put("question", e.get("title")); row.put("answer", e.get("body")); }
                        else { row.put("title", e.get("title")); row.put("body", e.get("body")); }
                        row.put("updated", e.get("updated_at"));
                        return row;
                    })
                    .collect(Collectors.toList());
            }
            if (sql.contains("FROM library_chapters")) {
                String courseId = (String) args[0];
                return chapters.values().stream()
                    .filter(ch -> Objects.equals(ch.get("course_id"), courseId))
                    .map(LinkedHashMap::new)
                    .collect(Collectors.toList());
            }
            throw new AssertionError("Unexpected list query: " + sql);
        }

        @Override public int run(String sql, Object... args) {
            if (sql.startsWith("INSERT INTO library_courses")) {
                courses.put((String) args[0], new LinkedHashMap<>(Map.of(
                    "id", args[0], "owner_id", args[1], "title", args[2], "description", args[3], "archived", false)));
                return 1;
            }
            if (sql.contains("UPDATE library_courses SET title")) {
                courses.get(args[2]).put("title", args[0]);
                courses.get(args[2]).put("description", args[1]);
                return 1;
            }
            if (sql.contains("UPDATE library_courses SET archived")) {
                courses.get(args[1]).put("archived", args[0]);
                return 1;
            }
            if (sql.contains("DELETE FROM library_courses")) {
                String courseId = (String) args[0];
                List<String> chapterIds = chapters.values().stream()
                    .filter(ch -> Objects.equals(ch.get("course_id"), courseId))
                    .map(ch -> (String) ch.get("id")).collect(Collectors.toList());
                links.removeIf(l -> chapterIds.contains(l.get("chapter_id")));
                entries.values().removeIf(e -> chapterIds.contains(e.get("chapter_id")));
                imports.removeIf(i -> chapterIds.contains(i.get("chapter_id")));
                chapters.values().removeIf(ch -> Objects.equals(ch.get("course_id"), courseId));
                courses.remove(courseId);
                return 1;
            }
            if (sql.startsWith("INSERT INTO library_chapters")) {
                chapters.put((String) args[0], new LinkedHashMap<>(Map.of(
                    "id", args[0], "course_id", args[1], "title", args[2], "archived", false)));
                return 1;
            }
            if (sql.contains("UPDATE library_chapters SET title")) {
                chapters.get(args[1]).put("title", args[0]);
                return 1;
            }
            if (sql.contains("UPDATE library_chapters SET archived")) {
                chapters.get(args[1]).put("archived", args[0]);
                return 1;
            }
            if (sql.contains("INTO library_materials")) {
                Map<String, Object> link = new LinkedHashMap<>();
                link.put("chapter_id", args[0]);
                link.put("material_id", args[1]);
                link.put("source", args.length >= 3 ? args[2] : "LINKED");
                links.add(link);
                return 1;
            }
            if (sql.contains("DELETE FROM library_materials")) {
                links.removeIf(l -> Objects.equals(l.get("chapter_id"), args[0]) && Objects.equals(l.get("material_id"), args[1]));
                return 1;
            }
            if (sql.startsWith("INSERT INTO library_entries")) {
                String kind = sql.contains("'CARD'") ? "CARD" : "NOTE";
                entries.put((String) args[0], new LinkedHashMap<>(Map.of(
                    "id", args[0], "chapter_id", args[1], "title", args[2], "body", args[3], "kind", kind,
                    "updated_at", "2026-01-01T00:00:00")));
                return 1;
            }
            if (sql.contains("UPDATE library_entries SET title")) {
                Map<String, Object> e = entries.get(args[2]);
                e.put("title", args[0]);
                e.put("body", args[1]);
                return 1;
            }
            if (sql.contains("DELETE FROM library_entries")) {
                entries.remove(args[0]);
                return 1;
            }
            if (sql.contains("UPDATE material SET state='DELETED'")) {
                Map<String, Object> m = materials.get(args[0]);
                boolean stillReferenced = links.stream().anyMatch(l -> Objects.equals(l.get("material_id"), args[0]));
                if (!stillReferenced) m.put("state", "DELETED");
                return stillReferenced ? 0 : 1;
            }
            if (sql.contains("UPDATE learning_tasks")) {
                learningTasksNulled = true;
                return 1;
            }
            if (sql.startsWith("INSERT INTO library_imports")) {
                imports.add(new LinkedHashMap<>(Map.of(
                    "owner_id", args[0], "request_id", args[1], "chapter_id", args[2], "material_id", args[3],
                    "request_digest", args[4])));
                return 1;
            }
            throw new AssertionError("Unexpected run: " + sql);
        }
    }
}
