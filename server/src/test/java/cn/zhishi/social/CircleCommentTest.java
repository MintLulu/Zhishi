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
 * 学习圈子模块 白盒测试（基本路径法）——{@link Circle} 评论 / 回复 / 评论公开状态 / 撤回评论。
 *
 * <p>{@code comment()} 在成果可见且班级开放评论的前提下发布评论或回复（带请求编号幂等）；
 * {@code commentVisibility()} 由评论作者在成果未锁定时切换公开 / 非公开；
 * {@code withdrawComment()} 删除本人评论（有待处理举报时禁止）。
 *
 * <pre>
 * 方法              V(G)  独立路径  测试用例
 * comment            5  C1..C5   commentCreates、commentCreatesReply、commentIdempotentSameRequest、
 *                                commentConflictChangedRequest、commentRejectsWhenDisabled、commentRejectsBlankText
 * commentVisibility  2  V1..V3   commentVisibilitySetsPublic、commentVisibilitySetsPrivate、commentVisibilityRejectsWhenLocked、commentVisibilityRejectsInvalid
 * withdrawComment    2  W1..W2   withdrawCommentDeletes、withdrawCommentRejectsPendingReport
 * </pre>
 */
class CircleCommentTest {
    private static final String CID = "00000000-0000-0000-0000-000000000010";
    private static final String UID = "00000000-0000-0000-0000-000000000030";
    private static final String OWNER = "00000000-0000-0000-0000-000000000031";
    private static final String POST = "00000000-0000-0000-0000-000000000040";
    private static final String COMMENT = "00000000-0000-0000-0000-000000000050";
    private static final String REPLY_TO = "00000000-0000-0000-0000-000000000051";
    private static final String RECORD = "00000000-0000-0000-0000-000000000060";

    private final Store db = mock(Store.class);
    private final SocialPolicy policy = mock(SocialPolicy.class);
    private final Notices notices = mock(Notices.class);
    private Circle circle;

    @BeforeEach
    void login() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(UID, "STUDENT", "ACTIVE", false), null, List.of()));
        var request = new MockHttpServletRequest();
        request.setAttribute(ClassScope.class.getName() + ".scope", CID);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        circle = new Circle(new SensitiveWords(List.of("刷单返现")), db, mock(Studies.class), mock(PostImages.class),
            policy, notices, mock(ClassScope.class), "Asia/Shanghai");
        when(db.run(anyString(), any(Object[].class))).thenReturn(1);
        when(db.find(anyString(), any(Object[].class))).thenReturn(Optional.empty());
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());
        when(db.count(anyString(), any(Object[].class))).thenReturn(0L);
        when(policy.settings()).thenReturn(new SocialPolicy.Settings(true, true, true, true, true));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private void stubPostDetail() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", POST);
        row.put("ownerId", OWNER);
        row.put("sharedWithClass", true);
        row.put("tags", "[]");
        row.put("recordId", RECORD);
        when(db.row(contains("WHERE p.class_id=? AND p.id=? AND"), eq(CID), eq(POST), eq(UID))).thenReturn(row);
    }

    private static Map<String, Object> existingComment(String text, String replyTo) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("owner_id", UID);
        row.put("post_id", POST);
        row.put("text", text);
        row.put("reply_to_id", replyTo);
        return row;
    }

    // ─── 评论 comment：V(G)=5 ───

    @Test
    @DisplayName("评论 C1：顶层评论 → 通知成果作者并写入")
    void commentCreates() {
        when(policy.lockVisible(POST)).thenReturn(Map.of("owner_id", OWNER));
        when(db.find(contains("FROM comments WHERE id=?"), eq(COMMENT))).thenReturn(Optional.empty());
        stubPostDetail();

        circle.comment(POST, Map.of("id", COMMENT, "text", "很棒"));

        verify(db).run(contains("INSERT INTO comments"), eq(COMMENT), eq(POST), eq(UID), eq("很棒"), isNull());
        verify(notices).comment(OWNER, POST, COMMENT, false);
    }

    @Test
    @DisplayName("评论 C2：回复评论 → 通知被回复评论作者")
    void commentCreatesReply() {
        when(policy.lockVisible(POST)).thenReturn(Map.of("owner_id", OWNER));
        when(db.find(contains("FROM comments WHERE id=?"), eq(COMMENT))).thenReturn(Optional.empty());
        when(db.row(contains("SELECT owner_id FROM comments"), eq(REPLY_TO), eq(POST)))
            .thenReturn(Map.of("owner_id", OWNER));
        stubPostDetail();

        circle.comment(POST, Map.of("id", COMMENT, "text", "同感", "replyTo", REPLY_TO));

        verify(db).run(contains("INSERT INTO comments"), eq(COMMENT), eq(POST), eq(UID), eq("同感"), eq(REPLY_TO));
        verify(notices).comment(OWNER, POST, COMMENT, true);
    }

    @Test
    @DisplayName("评论 C3：相同请求编号且字段一致 → 幂等返回详情（不重复写入）")
    void commentIdempotentSameRequest() {
        when(policy.lockVisible(POST)).thenReturn(Map.of("owner_id", OWNER));
        when(db.find(contains("FROM comments WHERE id=?"), eq(COMMENT))).thenReturn(Optional.of(
            existingComment("很棒", null)));
        stubPostDetail();

        Map<String, Object> result = (Map<String, Object>) circle.comment(POST, Map.of("id", COMMENT, "text", "很棒"));

        assertEquals(POST, result.get("id"));
        verify(db, never()).run(contains("INSERT INTO comments"), any(Object[].class));
    }

    @Test
    @DisplayName("评论 C4：相同请求编号但字段变化 → 409 冲突")
    void commentConflictChangedRequest() {
        when(policy.lockVisible(POST)).thenReturn(Map.of("owner_id", OWNER));
        when(db.find(contains("FROM comments WHERE id=?"), eq(COMMENT))).thenReturn(Optional.of(
            existingComment("旧文本", null)));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> circle.comment(POST, Map.of("id", COMMENT, "text", "新文本")));
        assertEquals(409, problem.status);
        assertEquals("评论请求编号冲突", problem.getMessage());
    }

    @Test
    @DisplayName("评论 C5：班级关闭评论 → 409")
    void commentRejectsWhenDisabled() {
        when(policy.lockVisible(POST)).thenReturn(Map.of("owner_id", OWNER));
        when(db.find(contains("FROM comments WHERE id=?"), eq(COMMENT))).thenReturn(Optional.empty());
        when(policy.settings()).thenReturn(new SocialPolicy.Settings(true, false, true, true, true));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> circle.comment(POST, Map.of("id", COMMENT, "text", "很棒")));
        assertEquals(409, problem.status);
        assertEquals("本班暂未开放评论", problem.getMessage());
        verify(db, never()).run(contains("INSERT INTO comments"), any(Object[].class));
    }

    @Test
    @DisplayName("评论 C6：text 空白 → 400")
    void commentRejectsBlankText() {
        when(policy.lockVisible(POST)).thenReturn(Map.of("owner_id", OWNER));
        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> circle.comment(POST, Map.of("id", COMMENT, "text", "  ")));
        assertEquals(400, problem.status);
    }

    // ─── 评论公开状态 commentVisibility：V(G)=2 ───

    @Test
    @DisplayName("评论可见性 V1：作者设为 PUBLIC → UPDATE visibility 并返回所属成果详情")
    void commentVisibilitySetsPublic() {
        when(db.row(contains("SELECT c.post_id AS postId"), eq(COMMENT), eq(UID), eq(CID)))
            .thenReturn(Map.of("postId", POST, "locked", false));
        stubPostDetail();

        circle.commentVisibility(COMMENT, Map.of("visibility", "PUBLIC"));

        verify(db).run(contains("UPDATE comments SET visibility=?"), eq("PUBLIC"), eq(COMMENT));
    }

    @Test
    @DisplayName("评论可见性 V2：作者设为 PRIVATE（自己可见）")
    void commentVisibilitySetsPrivate() {
        when(db.row(contains("SELECT c.post_id AS postId"), eq(COMMENT), eq(UID), eq(CID)))
            .thenReturn(Map.of("postId", POST, "locked", false));
        stubPostDetail();

        circle.commentVisibility(COMMENT, Map.of("visibility", "PRIVATE"));

        verify(db).run(contains("UPDATE comments SET visibility=?"), eq("PRIVATE"), eq(COMMENT));
    }

    @Test
    @DisplayName("评论可见性 V3：评论已被管理员锁定 → 409 需管理员恢复")
    void commentVisibilityRejectsWhenLocked() {
        when(db.row(contains("SELECT c.post_id AS postId"), eq(COMMENT), eq(UID), eq(CID)))
            .thenReturn(Map.of("postId", POST, "locked", true));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> circle.commentVisibility(COMMENT, Map.of("visibility", "PUBLIC")));
        assertEquals(409, problem.status);
        assertEquals("该评论已被管理员设为非公开，需管理员恢复", problem.getMessage());
    }

    @Test
    @DisplayName("评论可见性 V4：visibility 非 PUBLIC/PRIVATE → 400")
    void commentVisibilityRejectsInvalid() {
        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> circle.commentVisibility(COMMENT, Map.of("visibility", "SECRET")));
        assertEquals(400, problem.status);
    }

    // ─── 撤回评论 withdrawComment：V(G)=2 ───

    @Test
    @DisplayName("撤回评论 W1：无待处理举报 → 置 DELETED 并返回成果详情")
    void withdrawCommentDeletes() {
        when(db.row(contains("SELECT c.post_id AS postId"), eq(COMMENT), eq(UID), eq(CID)))
            .thenReturn(Map.of("postId", POST));
        stubPostDetail();

        circle.withdrawComment(COMMENT);

        verify(db).run(contains("UPDATE comments SET state='DELETED'"), eq(COMMENT));
    }

    @Test
    @DisplayName("撤回评论 W2：存在待处理举报 → 409 禁止删除")
    void withdrawCommentRejectsPendingReport() {
        when(db.row(contains("SELECT c.post_id AS postId"), eq(COMMENT), eq(UID), eq(CID)))
            .thenReturn(Map.of("postId", POST));
        when(db.count(contains("FROM post_reports WHERE comment_id=?"), eq(COMMENT))).thenReturn(1L);

        Api.Problem problem = assertThrows(Api.Problem.class, () -> circle.withdrawComment(COMMENT));
        assertEquals(409, problem.status);
        assertEquals("评论已有待处理举报，暂不可删除", problem.getMessage());
        verify(db, never()).run(contains("UPDATE comments SET state='DELETED'"), any(Object[].class));
    }
}
