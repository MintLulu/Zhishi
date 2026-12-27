package cn.zhishi.social;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import cn.zhishi.core.Api;
import cn.zhishi.moderation.SensitiveWords;
import cn.zhishi.study.Studies;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 学习圈子模块 白盒测试（基本路径法）——{@link Circle} 成果发布 / 编辑 / 公开状态切换 / 撤回。
 *
 * <p>{@code create()} 发布自习或复述成果（带请求编号幂等与「已发布他班」守卫）；
 * {@code edit()} 编辑本人成果（有待处理举报时禁止）；{@code visibility()} 由作者在成果未锁定时切换
 * 公开 / 非公开（公开受班级发布开关与成果资格约束）；{@code withdraw()} 撤回本人成果。
 *
 * <pre>
 * 方法          V(G)  独立路径  测试用例
 * create          8  C1..C8   createStudyPublishes、createRecitationPublishes、createIdempotentByRequestNumber、
 *                             createConflictsWhenRequestNumberReused、createConflictsWhenHiddenRequestNumber、
 *                             createReturnsExistingWhenPublished、createConflictsWhenPublishedElsewhere
 * edit            2  E1..E2   editUpdatesPost、editRejectsWhenPendingReport
 * visibility      4  V1..V4   visibilitySetsPublic、visibilitySetsPrivate、visibilityRejectsWhenLocked、
 *                             visibilityRejectsWhenPublishDisabled
 * withdraw        1  W1       withdrawSoftDeletesOwnPost
 * </pre>
 */
class CirclePublishTest {
    private static final String CID = "00000000-0000-0000-0000-000000000010";
    private static final String UID = "00000000-0000-0000-0000-000000000030";
    private static final String POST = "00000000-0000-0000-0000-000000000040";
    private static final String RECORD = "00000000-0000-0000-0000-000000000060";

    private final Store db = mock(Store.class);
    private final Studies studies = mock(Studies.class);
    private final SocialPolicy policy = mock(SocialPolicy.class);
    private Circle circle;

    @BeforeEach
    void login() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(UID, "STUDENT", "ACTIVE", false), null, List.of()));
        var request = new MockHttpServletRequest();
        request.setAttribute(ClassScope.class.getName() + ".scope", CID);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        circle = new Circle(new SensitiveWords(List.of("刷单返现")), db, studies, mock(PostImages.class),
            policy, mock(Notices.class), mock(ClassScope.class), "Asia/Shanghai");
        when(db.run(anyString(), any(Object[].class))).thenReturn(1);
        when(db.find(anyString(), any(Object[].class))).thenReturn(Optional.empty());
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());
        when(db.count(anyString(), any(Object[].class))).thenReturn(0L);
        when(db.json(any())).thenReturn("[]");
        when(policy.settings()).thenReturn(new SocialPolicy.Settings(true, true, true, true, true));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private void stubPostDetail(String id) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("ownerId", UID);
        row.put("sharedWithClass", true);
        row.put("tags", "[]");
        row.put("recordId", RECORD);
        when(db.row(contains("WHERE p.class_id=? AND p.id=? AND"), eq(CID), eq(id), eq(UID))).thenReturn(row);
        when(db.row(contains("WHERE p.id=? AND p.owner_id=?"), eq(id), eq(UID))).thenReturn(row);
    }

    private Map<String, Object> studyInput(String id, String text) {
        return Map.of("kind", "STUDY", "recordId", RECORD, "classId", CID, "id", id,
            "text", text, "tags", List.of(), "images", List.of());
    }

    private void stubStudyShareable() {
        when(db.row(startsWith("SELECT id FROM app_user"), eq(UID))).thenReturn(Map.of("id", UID));
        when(db.find(contains("publish_enabled"), eq(CID))).thenReturn(Optional.of(Map.of("id", CID)));
        when(studies.shareReason(eq(RECORD), anyBoolean())).thenReturn(null);
    }

    // ─── 成果发布 create：V(G)=8 ───

    @Test
    @DisplayName("发布 C1：自习成果发布成功 → INSERT posts 并返回成果详情")
    void createStudyPublishes() {
        stubStudyShareable();
        stubPostDetail(POST);

        Map<String, Object> result = (Map<String, Object>) circle.create(studyInput(POST, "学习成果"));

        verify(db).run(startsWith("INSERT INTO posts"), eq(POST), eq(UID), eq(CID), isNull(), eq(RECORD),
            eq("学习成果"), eq("[]"), any(), eq("未分类"), eq(""));
        assertEquals(POST, result.get("id"));
    }

    @Test
    @DisplayName("发布 C2：复述成果发布成功 → recitation_id 写入、study_id 为空")
    void createRecitationPublishes() {
        when(db.row(startsWith("SELECT id FROM app_user"), eq(UID))).thenReturn(Map.of("id", UID));
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("id", RECORD);
        rec.put("state", "COMPLETED");
        rec.put("text", "复述正文");
        rec.put("supplement_body", "");
        rec.put("owner_id", UID);
        rec.put("class_id", CID);
        rec.put("context_class_id", CID);
        rec.put("class_shared", true);
        rec.put("material_state", "ACTIVE");
        rec.put("ratingCount", 1);
        rec.put("pointCount", 1);
        when(db.row(contains("FROM recitation r"), eq(RECORD), eq(UID))).thenReturn(rec);
        when(db.list(contains("FROM school_class c JOIN class_membership"), any(Object[].class)))
            .thenReturn(List.of(Map.of("id", CID, "name", "班级")));
        stubPostDetail(POST);

        Map<String, Object> result = (Map<String, Object>) circle.create(
            Map.of("kind", "RECITATION", "recordId", RECORD, "classId", CID, "id", POST,
                "text", "复述成果", "tags", List.of(), "images", List.of()));

        verify(db).run(startsWith("INSERT INTO posts"), eq(POST), eq(UID), eq(CID), eq(RECORD), isNull(),
            eq("复述成果"), eq("[]"), any(), eq("未分类"), eq(""));
        assertEquals(POST, result.get("id"));
    }

    @Test
    @DisplayName("发布 C3：相同请求编号且指纹一致 → 幂等返回既有成果")
    void createIdempotentByRequestNumber() {
        stubStudyShareable();
        when(db.find(contains("request_digest"), eq(POST), eq(UID), eq(RECORD), eq("STUDY")))
            .thenReturn(Optional.of(prior(CID, null, "VISIBLE")));
        stubPostDetail(POST);

        Map<String, Object> result = (Map<String, Object>) circle.create(studyInput(POST, "学习成果"));

        assertEquals(POST, result.get("id"));
        verify(db, never()).run(startsWith("INSERT INTO posts"), any(Object[].class));
    }

    @Test
    @DisplayName("发布 C4：相同请求编号但班级不同 → 409 请求编号已使用")
    void createConflictsWhenRequestNumberReused() {
        stubStudyShareable();
        when(db.find(contains("request_digest"), eq(POST), eq(UID), eq(RECORD), eq("STUDY")))
            .thenReturn(Optional.of(prior("00000000-0000-0000-0000-000000000099", null, "VISIBLE")));

        Api.Problem problem = assertThrows(Api.Problem.class, () -> circle.create(studyInput(POST, "学习成果")));
        assertEquals(409, problem.status);
        assertEquals("成果请求编号已使用", problem.getMessage());
    }

    @Test
    @DisplayName("发布 C5：相同请求编号但成果已被下架 → 409 已被下架")
    void createConflictsWhenHiddenRequestNumber() {
        stubStudyShareable();
        when(db.find(contains("request_digest"), eq(POST), eq(UID), eq(RECORD), eq("STUDY")))
            .thenReturn(Optional.of(prior(CID, null, "HIDDEN")));

        Api.Problem problem = assertThrows(Api.Problem.class, () -> circle.create(studyInput(POST, "学习成果")));
        assertEquals(409, problem.status);
        assertEquals("该成果已被下架", problem.getMessage());
    }

    @Test
    @DisplayName("发布 C6：该记录已发布到本班（无请求编号）→ 返回既有成果")
    void createReturnsExistingWhenPublished() {
        stubStudyShareable();
        when(db.find(contains("FROM posts WHERE owner_id=? AND COALESCE"), eq(UID), eq(RECORD), eq("STUDY")))
            .thenReturn(Optional.of(Map.of("id", POST)));
        Map<String, Object> saved = new LinkedHashMap<>();
        saved.put("id", POST);
        saved.put("ownerId", UID);
        saved.put("sharedWithClass", true);
        saved.put("tags", "[]");
        saved.put("recordId", RECORD);
        saved.put("state", "VISIBLE");
        saved.put("classId", CID);
        when(db.row(contains("WHERE p.id=? FOR UPDATE OF p"), eq(POST))).thenReturn(saved);

        Map<String, Object> result = (Map<String, Object>) circle.create(
            Map.of("kind", "STUDY", "recordId", RECORD, "classId", CID, "text", "学习成果",
                "tags", List.of(), "images", List.of()));

        assertEquals(POST, result.get("id"));
        verify(db, never()).run(startsWith("INSERT INTO posts"), any(Object[].class));
    }

    @Test
    @DisplayName("发布 C7：该记录已发布到其他班级 → 409 已发布到其他班级")
    void createConflictsWhenPublishedElsewhere() {
        stubStudyShareable();
        when(db.find(contains("FROM posts WHERE owner_id=? AND COALESCE"), eq(UID), eq(RECORD), eq("STUDY")))
            .thenReturn(Optional.of(Map.of("id", POST)));
        when(db.row(contains("WHERE p.id=? FOR UPDATE OF p"), eq(POST)))
            .thenReturn(Map.of("state", "VISIBLE", "classId", "00000000-0000-0000-0000-000000000099"));

        Api.Problem problem = assertThrows(Api.Problem.class, () -> circle.create(studyInput(POST, "学习成果")));
        assertEquals(409, problem.status);
        assertEquals("该记录已发布到其他班级", problem.getMessage());
    }

    // ─── 编辑 edit：V(G)=2 ───

    @Test
    @DisplayName("编辑 E1：本人成果无待处理举报 → UPDATE text/tags/course/resultCard")
    void editUpdatesPost() {
        when(db.row(contains("FROM posts WHERE id=? AND owner_id=? AND class_id=? AND state='ACTIVE' AND NOT visibility_locked"),
            eq(POST), eq(UID), eq(CID))).thenReturn(Map.of("id", POST));
        stubPostDetail(POST);

        circle.edit(POST, Map.of("text", "新内容", "tags", List.of("DNA"), "images", List.of(), "course", "生物"));

        verify(db).run(contains("UPDATE posts SET text=?"), eq("新内容"), eq("[]"), eq("生物"), isNull(), eq(POST));
    }

    @Test
    @DisplayName("编辑 E2：存在待处理举报 → 409 禁止编辑")
    void editRejectsWhenPendingReport() {
        when(db.row(contains("FROM posts WHERE id=? AND owner_id=? AND class_id=? AND state='ACTIVE' AND NOT visibility_locked"),
            eq(POST), eq(UID), eq(CID))).thenReturn(Map.of("id", POST));
        when(db.count(contains("FROM post_reports WHERE post_id=?"), eq(POST))).thenReturn(1L);

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> circle.edit(POST, Map.of("text", "新内容", "tags", List.of(), "images", List.of())));
        assertEquals(409, problem.status);
        assertEquals("成果已有待处理举报，暂不可编辑", problem.getMessage());
    }

    // ─── 公开状态 visibility：V(G)=4 ───

    private void stubVisibilityRow(boolean locked) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("classId", CID);
        row.put("recitationId", null);
        row.put("studyId", RECORD);
        row.put("visibility_locked", locked);
        when(db.row(contains("SELECT class_id AS classId,recitation_id"), eq(POST), eq(UID), eq(CID)))
            .thenReturn(row);
    }

    private static Map<String, Object> prior(String classId, String digest, String state) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("class_id", classId);
        row.put("request_digest", digest);
        row.put("state", state);
        return row;
    }

    @Test
    @DisplayName("可见性 V1：设为 PUBLIC 且班级开放发布、成果仍具资格 → UPDATE")
    void visibilitySetsPublic() {
        stubVisibilityRow(false);
        when(db.find(contains("publish_enabled"), eq(CID))).thenReturn(Optional.of(Map.of("id", CID)));
        when(studies.shareReason(eq(RECORD), anyBoolean())).thenReturn(null);
        stubPostDetail(POST);

        circle.visibility(POST, Map.of("visibility", "PUBLIC"));

        verify(db).run(contains("UPDATE posts SET visibility=?"), eq("PUBLIC"), eq(POST));
    }

    @Test
    @DisplayName("可见性 V2：设为 PRIVATE（自己可见）→ 无需资格校验直接 UPDATE")
    void visibilitySetsPrivate() {
        stubVisibilityRow(false);
        stubPostDetail(POST);

        circle.visibility(POST, Map.of("visibility", "PRIVATE"));

        verify(db).run(contains("UPDATE posts SET visibility=?"), eq("PRIVATE"), eq(POST));
        verify(studies, never()).shareReason(anyString(), anyBoolean());
    }

    @Test
    @DisplayName("可见性 V3：成果已被管理员锁定 → 409 需管理员恢复")
    void visibilityRejectsWhenLocked() {
        stubVisibilityRow(true);

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> circle.visibility(POST, Map.of("visibility", "PUBLIC")));
        assertEquals(409, problem.status);
        assertEquals("该成果已被管理员设为非公开，需管理员恢复", problem.getMessage());
    }

    @Test
    @DisplayName("可见性 V4：设为 PUBLIC 但班级关闭发布 → 409")
    void visibilityRejectsWhenPublishDisabled() {
        stubVisibilityRow(false);
        when(policy.settings()).thenReturn(new SocialPolicy.Settings(true, true, true, false, true));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> circle.visibility(POST, Map.of("visibility", "PUBLIC")));
        assertEquals(409, problem.status);
        assertEquals("本班暂未开放发布", problem.getMessage());
    }

    // ─── 撤回 withdraw：V(G)=1 ───

    @Test
    @DisplayName("撤回 W1：本人成果 → 置 DELETED 并清理撤回副本")
    void withdrawSoftDeletesOwnPost() {
        when(db.row(contains("SELECT id FROM posts WHERE id=? AND owner_id=?"), eq(POST), eq(UID), eq(CID)))
            .thenReturn(Map.of("id", POST));

        assertEquals(Map.of("ok", true), circle.withdraw(POST));

        verify(db).run(contains("UPDATE posts SET state='DELETED'"), eq(POST));
    }
}
