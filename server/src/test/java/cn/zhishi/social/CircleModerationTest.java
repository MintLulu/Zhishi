package cn.zhishi.social;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import cn.zhishi.core.Api;
import cn.zhishi.moderation.SensitiveWords;
import cn.zhishi.study.Studies;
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
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 学习圈子模块 白盒测试（基本路径法）——{@link Circle} 管理端下架 / 恢复 / 内容软删除。
 *
 * <p>教师 / 管理员可把公开成果或评论设为非公开（{@code hidePost}/{@code hideComment}），
 * 由处理者或管理员恢复公开并解除限制（{@code restorePost}/{@code restoreComment}，恢复受班级公开发布开关约束）；
 * 处理举报时可软删除成果或评论及其回复（{@code deletePostForModeration}/{@code deleteCommentForModeration}）。
 *
 * <pre>
 * 方法                       V(G)  独立路径  测试用例
 * hidePost                     2  H1..H2   hidePostLocksAndNotifies、hidePostIdempotentWhenHidden、hidePostRequiresReason
 * restorePost                  3  R1..R3   restorePostUnlocks、restorePostRejectsWhenNotLocked、restorePostRejectsWhenPublishDisabled
 * hideComment                  3  HC1..HC3 hideCommentLocksAndNotifies、hideCommentIdempotentWhenHidden、hideCommentMissingWhenWithdrawn
 * restoreComment               3  RC1..RC3 restoreCommentUnlocks、restoreCommentRejectsWhenNotLocked、restoreCommentRejectsWhenPublishDisabled
 * deletePostForModeration      1  D1       deletePostForModerationSoftDeletes
 * deleteCommentForModeration   1  D2       deleteCommentForModerationSoftDeletesReplies
 * </pre>
 */
class CircleModerationTest {
    private static final String CID = "00000000-0000-0000-0000-000000000010";
    private static final String STAFF = "00000000-0000-0000-0000-000000000020";
    private static final String OWNER = "00000000-0000-0000-0000-000000000030";
    private static final String POST = "00000000-0000-0000-0000-000000000040";
    private static final String COMMENT = "00000000-0000-0000-0000-000000000050";

    private final Store db = mock(Store.class);
    private final Notices notices = mock(Notices.class);
    private Circle circle;

    @BeforeEach
    void login() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(STAFF, "TEACHER", "ACTIVE", false), null, List.of()));
        var request = new MockHttpServletRequest();
        request.setAttribute(ClassScope.class.getName() + ".scope", CID);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        circle = new Circle(new SensitiveWords(List.of("刷单返现")), db, mock(Studies.class), mock(PostImages.class),
            mock(SocialPolicy.class), notices, mock(ClassScope.class), "Asia/Shanghai");
        when(db.run(anyString(), any(Object[].class))).thenReturn(1);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    // ─── 成果下架 hidePost：V(G)=2 ───

    @Test
    @DisplayName("下架 H1：VISIBLE 成果 → 锁定非公开、写审计并通知作者")
    void hidePostLocksAndNotifies() {
        when(db.row(contains("visibility='PUBLIC' OR visibility_locked"), eq(POST), eq(CID)))
            .thenReturn(Map.of("ownerId", OWNER, "state", "VISIBLE"));

        assertEquals(Map.of("ok", true), circle.hidePost(POST, Map.of("reason", "不当内容")));

        verify(db).run(contains("visibility='PRIVATE',visibility_locked=TRUE"), eq(STAFF), eq("不当内容"), eq(POST));
        verify(db).run(contains("INSERT INTO audit"), eq(STAFF), eq("POST_HIDE"), eq("POST"), eq(POST), eq("不当内容"), eq(CID));
        verify(notices).moderation(OWNER, false, "不当内容");
    }

    @Test
    @DisplayName("下架 H2：已 HIDDEN 成果 → 幂等返回（不再写库、不通知）")
    void hidePostIdempotentWhenHidden() {
        when(db.row(contains("visibility='PUBLIC' OR visibility_locked"), eq(POST), eq(CID)))
            .thenReturn(Map.of("ownerId", OWNER, "state", "HIDDEN"));

        assertEquals(Map.of("ok", true), circle.hidePost(POST, Map.of("reason", "不当内容")));

        verifyNoInteractions(notices);
        verify(db, never()).run(contains("visibility='PRIVATE',visibility_locked=TRUE"), any(Object[].class));
    }

    @Test
    @DisplayName("下架 H3：reason 空白 → 400")
    void hidePostRequiresReason() {
        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> circle.hidePost(POST, Map.of("reason", "  ")));
        assertEquals(400, problem.status);
    }

    // ─── 成果恢复 restorePost：V(G)=3 ───

    @Test
    @DisplayName("恢复 R1：已锁定且班级开放发布 → 解除锁定并写审计")
    void restorePostUnlocks() {
        when(db.row(contains("p.visibility_locked AS locked"), eq(POST), eq(CID)))
            .thenReturn(Map.of("state", "ACTIVE", "locked", true, "publishEnabled", true));

        assertEquals(Map.of("ok", true), circle.restorePost(POST, Map.of("reason", "已整改")));

        verify(db).run(contains("visibility='PUBLIC',visibility_locked=FALSE"), eq(POST));
        verify(db).run(contains("INSERT INTO audit"), eq(STAFF), eq("POST_RESTORE"), eq("POST"), eq(POST), eq("已整改"), eq(CID));
    }

    @Test
    @DisplayName("恢复 R2：成果未被管理员锁定 → 409")
    void restorePostRejectsWhenNotLocked() {
        when(db.row(contains("p.visibility_locked AS locked"), eq(POST), eq(CID)))
            .thenReturn(Map.of("state", "ACTIVE", "locked", false, "publishEnabled", true));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> circle.restorePost(POST, Map.of("reason", "已整改")));
        assertEquals(409, problem.status);
        assertEquals("该成果未被管理员设为非公开", problem.getMessage());
    }

    @Test
    @DisplayName("恢复 R3：班级已关闭公开发布 → 409")
    void restorePostRejectsWhenPublishDisabled() {
        when(db.row(contains("p.visibility_locked AS locked"), eq(POST), eq(CID)))
            .thenReturn(Map.of("state", "ACTIVE", "locked", true, "publishEnabled", false));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> circle.restorePost(POST, Map.of("reason", "已整改")));
        assertEquals(409, problem.status);
        assertEquals("班级已关闭公开发布", problem.getMessage());
    }

    // ─── 评论下架 hideComment：V(G)=3 ───

    @Test
    @DisplayName("评论下架 HC1：VISIBLE 评论 → 锁定非公开、审计并通知评论作者")
    void hideCommentLocksAndNotifies() {
        when(db.row(contains("SELECT post_id FROM comments"), eq(COMMENT))).thenReturn(Map.of("post_id", POST));
        when(db.row(contains("SELECT id FROM posts WHERE id=? AND class_id=? AND state='ACTIVE' FOR UPDATE"), eq(POST), eq(CID)))
            .thenReturn(Map.of("id", POST));
        when(db.row(contains("SELECT owner_id AS ownerId"), eq(COMMENT), eq(POST)))
            .thenReturn(Map.of("ownerId", OWNER, "state", "VISIBLE"));

        assertEquals(Map.of("ok", true), circle.hideComment(COMMENT, Map.of("reason", "不当评论")));

        verify(db).run(contains("UPDATE comments SET visibility='PRIVATE',visibility_locked=TRUE"), eq(STAFF), eq("不当评论"), eq(COMMENT));
        verify(db).run(contains("INSERT INTO audit"), eq(STAFF), eq("COMMENT_HIDE"), eq("COMMENT"), eq(COMMENT), eq("不当评论"), eq(CID));
        verify(notices).moderation(OWNER, true, "不当评论");
    }

    @Test
    @DisplayName("评论下架 HC2：已 HIDDEN 评论 → 幂等返回")
    void hideCommentIdempotentWhenHidden() {
        when(db.row(contains("SELECT post_id FROM comments"), eq(COMMENT))).thenReturn(Map.of("post_id", POST));
        when(db.row(contains("SELECT id FROM posts WHERE id=? AND class_id=? AND state='ACTIVE' FOR UPDATE"), eq(POST), eq(CID)))
            .thenReturn(Map.of("id", POST));
        when(db.row(contains("SELECT owner_id AS ownerId"), eq(COMMENT), eq(POST)))
            .thenReturn(Map.of("ownerId", OWNER, "state", "HIDDEN"));

        assertEquals(Map.of("ok", true), circle.hideComment(COMMENT, Map.of("reason", "不当评论")));
        verifyNoInteractions(notices);
    }

    @Test
    @DisplayName("评论下架 HC3：已撤回（WITHDRAWN）评论 → 404")
    void hideCommentMissingWhenWithdrawn() {
        when(db.row(contains("SELECT post_id FROM comments"), eq(COMMENT))).thenReturn(Map.of("post_id", POST));
        when(db.row(contains("SELECT id FROM posts WHERE id=? AND class_id=? AND state='ACTIVE' FOR UPDATE"), eq(POST), eq(CID)))
            .thenReturn(Map.of("id", POST));
        when(db.row(contains("SELECT owner_id AS ownerId"), eq(COMMENT), eq(POST)))
            .thenReturn(Map.of("ownerId", OWNER, "state", "WITHDRAWN"));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> circle.hideComment(COMMENT, Map.of("reason", "不当评论")));
        assertEquals(404, problem.status);
    }

    // ─── 评论恢复 restoreComment：V(G)=3 ───

    @Test
    @DisplayName("评论恢复 RC1：已锁定且班级开放发布 → 解除锁定")
    void restoreCommentUnlocks() {
        when(db.row(contains("FROM comments c JOIN posts p"), eq(COMMENT), eq(CID)))
            .thenReturn(Map.of("locked", true, "publishEnabled", true));

        assertEquals(Map.of("ok", true), circle.restoreComment(COMMENT, Map.of("reason", "已整改")));

        verify(db).run(contains("UPDATE comments SET visibility='PUBLIC',visibility_locked=FALSE"), eq(COMMENT));
        verify(db).run(contains("INSERT INTO audit"), eq(STAFF), eq("COMMENT_RESTORE"), eq("COMMENT"), eq(COMMENT), eq("已整改"), eq(CID));
    }

    @Test
    @DisplayName("评论恢复 RC2：评论未被锁定 → 409")
    void restoreCommentRejectsWhenNotLocked() {
        when(db.row(contains("FROM comments c JOIN posts p"), eq(COMMENT), eq(CID)))
            .thenReturn(Map.of("locked", false, "publishEnabled", true));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> circle.restoreComment(COMMENT, Map.of("reason", "已整改")));
        assertEquals(409, problem.status);
        assertEquals("该评论未被管理员设为非公开", problem.getMessage());
    }

    @Test
    @DisplayName("评论恢复 RC3：班级已关闭公开发布 → 409")
    void restoreCommentRejectsWhenPublishDisabled() {
        when(db.row(contains("FROM comments c JOIN posts p"), eq(COMMENT), eq(CID)))
            .thenReturn(Map.of("locked", true, "publishEnabled", false));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> circle.restoreComment(COMMENT, Map.of("reason", "已整改")));
        assertEquals(409, problem.status);
        assertEquals("班级已关闭公开发布", problem.getMessage());
    }

    // ─── 软删除 deletePostForModeration / deleteCommentForModeration：V(G)=1 ───

    @Test
    @DisplayName("软删除 D1：成果软删除 → 同步删除评论与互动（保留举报与审计）")
    void deletePostForModerationSoftDeletes() {
        when(db.row(contains("SELECT id FROM posts WHERE id=? AND class_id=? FOR UPDATE"), eq(POST), eq(CID)))
            .thenReturn(Map.of("id", POST));

        circle.deletePostForModeration(POST);

        verify(db).run(contains("UPDATE posts SET state='DELETED'"), eq(POST));
        verify(db).run(contains("UPDATE comments SET state='DELETED' WHERE post_id=?"), eq(POST));
        verify(db).run(contains("DELETE FROM post_reactions WHERE post_id=?"), eq(POST));
    }

    @Test
    @DisplayName("软删除 D2：评论软删除 → 连带删除其回复")
    void deleteCommentForModerationSoftDeletesReplies() {
        when(db.row(contains("SELECT post_id FROM comments"), eq(COMMENT))).thenReturn(Map.of("post_id", POST));
        when(db.row(contains("SELECT id FROM posts WHERE id=? AND class_id=? FOR UPDATE"), eq(POST), eq(CID)))
            .thenReturn(Map.of("id", POST));

        circle.deleteCommentForModeration(COMMENT);

        verify(db).run(contains("UPDATE comments SET state='DELETED' WHERE (id=? OR reply_to_id=?)"), eq(COMMENT), eq(COMMENT));
    }
}
