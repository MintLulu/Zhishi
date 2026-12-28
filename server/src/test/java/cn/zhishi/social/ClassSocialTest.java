package cn.zhishi.social;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import cn.zhishi.core.Api;
import cn.zhishi.admin.ClassSocial;
import cn.zhishi.moderation.SensitiveWords;
import java.util.HashMap;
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
 * 学习圈子模块 白盒测试（基本路径法）——{@link ClassSocial} 举报处理 / 班级公告 / 班级圈子开关写入。
 *
 * <p>{@code resolve()} 按 HIDE / DELETE / DISMISS 处理举报：HIDE 委托成果或评论下架（目标已删除则直接归为删除），
 * DELETE 软删除成果或评论，DISMISS 驳回；已处理的举报支持幂等重放、不同决议冲突；删除时同时通知发布者；
 * {@code publish()}/{@code withdraw()} 维护班级公告；{@code settings()} 写入班级点赞 / 评论 / 举报 / 发布 / 收藏开关。
 *
 * <pre>
 * 方法        V(G)  独立路径  测试用例
 * resolve      12  R1..R9   resolveHidePost、resolveHideComment、resolveHideFallsBackToDeletedWhenTargetGone、
 *                           resolveDeletePost、resolveDeleteComment、resolveDismiss、resolveIdempotent、
 *                           resolveConflictAlreadyHandled、resolveRejectsInvalidAction
 * publish       3  P1..P3   publishCreatesAnnouncement、publishIdempotent、publishConflictChangedContent
 * withdraw      2  W1..W2   withdrawHidesVisible、withdrawNoopWhenHidden
 * settings(PUT) 2  S1..S3   settingsWritesWhenChanged、settingsNoopWhenUnchanged、settingsRequiresReason
 * </pre>
 */
class ClassSocialTest {
    private static final String CID = "00000000-0000-0000-0000-000000000010";
    private static final String STAFF = "00000000-0000-0000-0000-000000000020";
    private static final String REPORTER = "00000000-0000-0000-0000-000000000030";
    private static final String PUBLISHER = "00000000-0000-0000-0000-000000000031";
    private static final String POST = "00000000-0000-0000-0000-000000000040";
    private static final String COMMENT = "00000000-0000-0000-0000-000000000050";
    private static final String REPORT = "00000000-0000-0000-0000-000000000060";
    private static final String ANN = "00000000-0000-0000-0000-000000000070";

    private final Store db = mock(Store.class);
    private final Circle circle = mock(Circle.class);
    private final SocialPolicy policy = mock(SocialPolicy.class);
    private final Notices notices = mock(Notices.class);
    private ClassSocial social;

    @BeforeEach
    void login() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(STAFF, "TEACHER", "ACTIVE", false), null, List.of()));
        var request = new MockHttpServletRequest();
        request.setAttribute(ClassScope.class.getName() + ".scope", CID);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        social = new ClassSocial(new SensitiveWords(List.of("刷单返现")), db, circle, policy, notices);
        when(db.run(anyString(), any(Object[].class))).thenReturn(1);
        when(db.find(anyString(), any(Object[].class))).thenReturn(Optional.empty());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private void stubLookupAndReport(String commentId, String state, String resolution) {
        when(db.row(contains("SELECT p.id FROM post_reports"), eq(REPORT), eq(CID))).thenReturn(Map.of("id", POST));
        Map<String, Object> report = new HashMap<>();
        report.put("reporter_id", REPORTER);
        report.put("publisher_id", PUBLISHER);
        report.put("comment_id", commentId);
        report.put("state", state);
        report.put("resolution", resolution);
        when(db.row(contains("SELECT reporter_id"), eq(REPORT), eq(POST))).thenReturn(report);
    }

    // ─── 举报处理 resolve：V(G)=12 ───

    @Test
    @DisplayName("举报处理 R1：HIDE 成果举报 → 下架成果并通知举报者")
    void resolveHidePost() {
        stubLookupAndReport(null, "OPEN", null);
        when(db.row(contains("SELECT p.state AS postState"), isNull(), eq(POST), eq(CID)))
            .thenReturn(Map.of("postState", "ACTIVE", "commentState", "ACTIVE"));

        assertEquals(Map.of("ok", true), social.resolve(REPORT, Map.of("action", "HIDE", "reason", "违规")));

        verify(circle).hidePost(POST, Map.of("reason", "违规"));
        verify(db).run(contains("UPDATE post_reports SET state=?"), eq("HIDDEN"), eq("违规"), eq(STAFF), eq(REPORT));
        verify(notices).report(REPORTER, REPORT, "违规");
    }

    @Test
    @DisplayName("举报处理 R2：HIDE 评论举报 → 下架评论")
    void resolveHideComment() {
        stubLookupAndReport(COMMENT, "OPEN", null);
        when(db.row(contains("SELECT p.state AS postState"), eq(COMMENT), eq(POST), eq(CID)))
            .thenReturn(Map.of("postState", "ACTIVE", "commentState", "ACTIVE"));

        social.resolve(REPORT, Map.of("action", "HIDE", "reason", "违规"));

        verify(circle).hideComment(COMMENT, Map.of("reason", "违规"));
        verify(db).run(contains("UPDATE post_reports SET state=?"), eq("HIDDEN"), eq("违规"), eq(STAFF), eq(REPORT));
    }

    @Test
    @DisplayName("举报处理 R3：HIDE 但目标已删除 → 归为 DELETED（不调用下架）")
    void resolveHideFallsBackToDeletedWhenTargetGone() {
        stubLookupAndReport(null, "OPEN", null);
        when(db.row(contains("SELECT p.state AS postState"), isNull(), eq(POST), eq(CID)))
            .thenReturn(Map.of("postState", "DELETED", "commentState", "ACTIVE"));

        social.resolve(REPORT, Map.of("action", "HIDE", "reason", "违规"));

        verifyNoInteractions(circle);
        verify(db).run(contains("UPDATE post_reports SET state=?"), eq("DELETED"), eq("违规"), eq(STAFF), eq(REPORT));
        // 删除时同时通知举报者与发布者
        verify(notices).report(REPORTER, REPORT, "违规");
        verify(notices).report(PUBLISHER, REPORT, "违规");
    }

    @Test
    @DisplayName("举报处理 R4：DELETE 成果举报 → 软删除成果并通知发布者")
    void resolveDeletePost() {
        stubLookupAndReport(null, "OPEN", null);

        social.resolve(REPORT, Map.of("action", "DELETE", "reason", "违规"));

        verify(circle).deletePostForModeration(POST);
        verify(db).run(contains("UPDATE post_reports SET state=?"), eq("DELETED"), eq("违规"), eq(STAFF), eq(REPORT));
        verify(notices).report(REPORTER, REPORT, "违规");
        verify(notices).report(PUBLISHER, REPORT, "违规");
    }

    @Test
    @DisplayName("举报处理 R5：DELETE 评论举报 → 软删除评论")
    void resolveDeleteComment() {
        stubLookupAndReport(COMMENT, "OPEN", null);

        social.resolve(REPORT, Map.of("action", "DELETE", "reason", "违规"));

        verify(circle).deleteCommentForModeration(COMMENT);
        verify(db).run(contains("UPDATE post_reports SET state=?"), eq("DELETED"), eq("违规"), eq(STAFF), eq(REPORT));
    }

    @Test
    @DisplayName("举报处理 R6：DISMISS 驳回 → 存 REJECTED，仅通知举报者")
    void resolveDismiss() {
        stubLookupAndReport(null, "OPEN", null);

        social.resolve(REPORT, Map.of("action", "DISMISS", "reason", "复核无违规"));

        verifyNoInteractions(circle);
        verify(db).run(contains("UPDATE post_reports SET state=?"), eq("REJECTED"), eq("复核无违规"), eq(STAFF), eq(REPORT));
        verify(notices).report(REPORTER, REPORT, "复核无违规");
        verify(notices, never()).report(eq(PUBLISHER), any(), any());
    }

    @Test
    @DisplayName("举报处理 R7：已处理举报、决议一致 → 幂等返回 ok")
    void resolveIdempotent() {
        stubLookupAndReport(null, "HIDDEN", "违规");

        assertEquals(Map.of("ok", true), social.resolve(REPORT, Map.of("action", "HIDE", "reason", "违规")));
        verifyNoInteractions(circle);
    }

    @Test
    @DisplayName("举报处理 R8：已处理举报、决议不同 → 409 该举报已处理")
    void resolveConflictAlreadyHandled() {
        stubLookupAndReport(null, "HIDDEN", "旧理由");

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> social.resolve(REPORT, Map.of("action", "HIDE", "reason", "新理由")));
        assertEquals(409, problem.status);
        assertEquals("该举报已处理", problem.getMessage());
    }

    @Test
    @DisplayName("举报处理 R9：action 非法 → 400")
    void resolveRejectsInvalidAction() {
        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> social.resolve(REPORT, Map.of("action", "BAN", "reason", "违规")));
        assertEquals(400, problem.status);
    }

    // ─── 班级公告 publish / withdraw ───

    @Test
    @DisplayName("公告 P1：发布新公告 → INSERT 并写审计")
    void publishCreatesAnnouncement() {
        when(db.row(startsWith("SELECT id FROM app_user"), eq(STAFF))).thenReturn(Map.of("id", STAFF));
        when(db.find(contains("FROM notices WHERE id=? AND class_id=?"), eq(ANN), eq(CID))).thenReturn(Optional.empty());

        Map<String, Object> result = (Map<String, Object>) social.publish(Map.of("id", ANN, "title", "标题", "body", "正文"));

        assertEquals(ANN, result.get("id"));
        verify(db).run(contains("INSERT INTO notices"), eq(ANN), eq(CID), eq(STAFF), eq("标题"), eq("正文"));
        verify(db).run(contains("INSERT INTO audit"), eq(STAFF), eq("ANNOUNCEMENT_PUBLISH"), eq("CIRCLE"), eq(ANN), eq("发布班级公告"), eq(CID));
    }

    @Test
    @DisplayName("公告 P2：相同编号且内容一致 → 幂等返回")
    void publishIdempotent() {
        when(db.row(startsWith("SELECT id FROM app_user"), eq(STAFF))).thenReturn(Map.of("id", STAFF));
        when(db.find(contains("FROM notices WHERE id=? AND class_id=?"), eq(ANN), eq(CID)))
            .thenReturn(Optional.of(Map.of("title", "标题", "body", "正文")));

        Map<String, Object> result = (Map<String, Object>) social.publish(Map.of("id", ANN, "title", "标题", "body", "正文"));

        assertEquals(ANN, result.get("id"));
        verify(db, never()).run(contains("INSERT INTO notices"), any(Object[].class));
    }

    @Test
    @DisplayName("公告 P3：相同编号但内容变化 → 409 公告编号已使用")
    void publishConflictChangedContent() {
        when(db.row(startsWith("SELECT id FROM app_user"), eq(STAFF))).thenReturn(Map.of("id", STAFF));
        when(db.find(contains("FROM notices WHERE id=? AND class_id=?"), eq(ANN), eq(CID)))
            .thenReturn(Optional.of(Map.of("title", "旧标题", "body", "正文")));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> social.publish(Map.of("id", ANN, "title", "新标题", "body", "正文")));
        assertEquals(409, problem.status);
        assertEquals("公告编号已使用", problem.getMessage());
    }

    @Test
    @DisplayName("公告撤回 W1：可见公告 → 置 visible=FALSE 并写审计")
    void withdrawHidesVisible() {
        when(db.row(contains("SELECT visible FROM notices"), eq(ANN), eq(CID))).thenReturn(Map.of("visible", true));

        assertEquals(Map.of("ok", true), social.withdraw(ANN));

        verify(db).run(contains("UPDATE notices SET visible=FALSE"), eq(ANN));
        verify(db).run(contains("INSERT INTO audit"), eq(STAFF), eq("ANNOUNCEMENT_WITHDRAW"), eq("CIRCLE"), eq(ANN), eq("撤回班级公告"), eq(CID));
    }

    @Test
    @DisplayName("公告撤回 W2：已隐藏公告 → 幂等返回（不写库）")
    void withdrawNoopWhenHidden() {
        when(db.row(contains("SELECT visible FROM notices"), eq(ANN), eq(CID))).thenReturn(Map.of("visible", false));

        assertEquals(Map.of("ok", true), social.withdraw(ANN));
        verify(db, never()).run(contains("UPDATE notices SET visible=FALSE"), any(Object[].class));
    }

    // ─── 班级圈子开关 settings(PUT)：V(G)=2 ───

    @Test
    @DisplayName("开关 S1：入参与当前不同 → UPDATE 并写审计")
    void settingsWritesWhenChanged() {
        when(db.row(contains("SELECT id FROM school_class WHERE id=? FOR UPDATE"), eq(CID))).thenReturn(Map.of("id", CID));
        when(policy.settings()).thenReturn(new SocialPolicy.Settings(true, true, true, true, true));

        social.settings(Map.of("reason", "关闭点赞", "likesEnabled", false, "commentsEnabled", true,
            "reportsEnabled", true, "publishEnabled", true, "bookmarksEnabled", true));

        verify(db).run(contains("UPDATE school_class SET likes_enabled=?"), eq(false), eq(true), eq(true), eq(true), eq(true), eq(CID));
        verify(db).run(contains("INSERT INTO audit"), eq(STAFF), eq("CIRCLE_SETTINGS"), eq("CIRCLE"), eq(STAFF), eq("关闭点赞"), eq(CID));
    }

    @Test
    @DisplayName("开关 S2：入参与当前一致 → 直接返回（不写库）")
    void settingsNoopWhenUnchanged() {
        when(db.row(contains("SELECT id FROM school_class WHERE id=? FOR UPDATE"), eq(CID))).thenReturn(Map.of("id", CID));
        when(policy.settings()).thenReturn(new SocialPolicy.Settings(true, true, true, true, true));

        social.settings(Map.of("reason", "无变化", "likesEnabled", true, "commentsEnabled", true,
            "reportsEnabled", true, "publishEnabled", true, "bookmarksEnabled", true));

        verify(db, never()).run(contains("UPDATE school_class SET likes_enabled=?"), any(Object[].class));
    }

    @Test
    @DisplayName("开关 S3：reason 空白 → 400")
    void settingsRequiresReason() {
        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> social.settings(Map.of("reason", " ", "likesEnabled", true, "commentsEnabled", true, "reportsEnabled", true)));
        assertEquals(400, problem.status);
    }
}
