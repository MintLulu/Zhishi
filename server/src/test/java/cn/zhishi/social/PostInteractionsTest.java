package cn.zhishi.social;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import cn.zhishi.core.Api;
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
 * 学习圈子模块 白盒测试（基本路径法）——{@link PostInteractions} 点赞 / 收藏 / 举报 / 课程标签 / 班级开关读取。
 *
 * <p>{@code like}/{@code bookmark} 在成果可见的前提下受班级开关约束并写入 / 删除互动标记；
 * {@code report} 支持成果举报与评论举报、幂等重放与重复冲突、受班级举报开关约束；
 * {@code courses()} 读取可见成果的去重课程标签。
 *
 * <pre>
 * 方法         V(G)  独立路径    测试用例
 * like           2  L1..L2     likeEnablesMark、likeDisablesMark、likeRejectsWhenDisabled
 * bookmark       2  B1..B2     bookmarkEnablesMark、bookmarkDisablesMark、bookmarkRejectsWhenDisabled
 * report         5  R1..R5     reportPostCreates、reportCommentCreates、reportIdempotentSameReason、
 *                              reportConflictDifferentReason、reportRejectsWhenDisabled、reportRejectsBlankReason
 * courses        1  C1         coursesReturnsDistinctLabels
 * settings       1  S1         settingsDelegatesToPolicy
 * </pre>
 */
class PostInteractionsTest {
    private static final String CID = "00000000-0000-0000-0000-000000000010";
    private static final String UID = "00000000-0000-0000-0000-000000000030";
    private static final String POST = "00000000-0000-0000-0000-000000000040";
    private static final String COMMENT = "00000000-0000-0000-0000-000000000050";
    private static final String REPORT = "00000000-0000-0000-0000-000000000060";

    private final Store db = mock(Store.class);
    private final SocialPolicy policy = mock(SocialPolicy.class);
    private final PostInteractions interactions = new PostInteractions(db, policy);

    @BeforeEach
    void login() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(UID, "STUDENT", "ACTIVE", false), null, List.of()));
        var request = new MockHttpServletRequest();
        request.setAttribute(ClassScope.class.getName() + ".scope", CID);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        when(db.run(anyString(), any(Object[].class))).thenReturn(1);
        when(db.find(anyString(), any(Object[].class))).thenReturn(Optional.empty());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private SocialPolicy.Settings settings(boolean likes, boolean comments, boolean reports,
            boolean publish, boolean bookmarks) {
        return new SocialPolicy.Settings(likes, comments, reports, publish, bookmarks);
    }

    // ─── 点赞 like：V(G)=2（开关 + 写入/删除标记） ───

    @Test
    @DisplayName("点赞 L1：enabled=true 且班级开放 → INSERT 标记并返回点赞数")
    void likeEnablesMark() {
        when(policy.settings()).thenReturn(settings(true, true, true, true, true));
        when(db.count(anyString(), eq(POST))).thenReturn(3L);

        Map<String, Object> result = (Map<String, Object>) interactions.like(POST, Map.of("enabled", true));

        verify(db).run(contains("INSERT INTO post_reactions"), eq(POST), eq(UID), eq("LIKE"));
        assertEquals(true, result.get("liked"));
        assertEquals(3L, result.get("likeCount"));
    }

    @Test
    @DisplayName("点赞 L2：enabled=false → DELETE 标记（无需检查开关）")
    void likeDisablesMark() {
        Map<String, Object> result = (Map<String, Object>) interactions.like(POST, Map.of("enabled", false));

        verify(db).run(contains("DELETE FROM post_reactions"), eq(POST), eq(UID), eq("LIKE"));
        assertEquals(false, result.get("liked"));
    }

    @Test
    @DisplayName("点赞 L3：enabled=true 但班级关闭点赞 → 409")
    void likeRejectsWhenDisabled() {
        when(policy.settings()).thenReturn(settings(false, true, true, true, true));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> interactions.like(POST, Map.of("enabled", true)));
        assertEquals(409, problem.status);
        assertEquals("本班暂未开放点赞", problem.getMessage());
        verify(db, never()).run(contains("INSERT INTO post_reactions"), any(Object[].class));
    }

    @Test
    @DisplayName("点赞 L4：enabled 非布尔 → 400")
    void likeRejectsNonBoolean() {
        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> interactions.like(POST, Map.of("enabled", "yes")));
        assertEquals(400, problem.status);
    }

    // ─── 收藏 bookmark：V(G)=2 ───

    @Test
    @DisplayName("收藏 B1：enabled=true 且班级开放 → INSERT 标记")
    void bookmarkEnablesMark() {
        when(policy.settings()).thenReturn(settings(true, true, true, true, true));

        Map<String, Object> result = (Map<String, Object>) interactions.bookmark(POST, Map.of("enabled", true));

        verify(db).run(contains("INSERT INTO post_reactions"), eq(POST), eq(UID), eq("BOOKMARK"));
        assertEquals(true, result.get("saved"));
    }

    @Test
    @DisplayName("收藏 B2：enabled=false → DELETE 标记")
    void bookmarkDisablesMark() {
        Map<String, Object> result = (Map<String, Object>) interactions.bookmark(POST, Map.of("enabled", false));

        verify(db).run(contains("DELETE FROM post_reactions"), eq(POST), eq(UID), eq("BOOKMARK"));
        assertEquals(false, result.get("saved"));
    }

    @Test
    @DisplayName("收藏 B3：enabled=true 但班级关闭收藏 → 409")
    void bookmarkRejectsWhenDisabled() {
        when(policy.settings()).thenReturn(settings(true, true, true, true, false));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> interactions.bookmark(POST, Map.of("enabled", true)));
        assertEquals(409, problem.status);
        assertEquals("本班暂未开放收藏", problem.getMessage());
    }

    // ─── 举报 report：V(G)=5 ───

    @Test
    @DisplayName("举报 R1：成果举报（无 commentId）→ INSERT 并返回 OPEN")
    void reportPostCreates() {
        when(policy.settings()).thenReturn(settings(true, true, true, true, true));

        Map<String, Object> result = (Map<String, Object>) interactions.report(POST, Map.of("reason", "内容违规"));

        verify(db).run(contains("INSERT INTO post_reports"), any(), eq(UID), eq(POST), isNull(),
            eq("内容违规"), eq(POST));
        assertEquals("OPEN", result.get("state"));
        assertNotNull(result.get("id"));
    }

    @Test
    @DisplayName("举报 R2：评论举报（携带 commentId）→ 校验评论存在后 INSERT")
    void reportCommentCreates() {
        when(policy.settings()).thenReturn(settings(true, true, true, true, true));
        when(db.row(contains("FROM comments WHERE id=?"), eq(COMMENT), eq(POST))).thenReturn(Map.of("id", COMMENT));

        Map<String, Object> result = (Map<String, Object>) interactions.report(POST,
            Map.of("reason", "评论不当", "commentId", COMMENT));

        verify(db).run(contains("INSERT INTO post_reports"), any(), eq(UID), eq(POST), eq(COMMENT),
            eq("评论不当"), eq(COMMENT));
        assertEquals("OPEN", result.get("state"));
    }

    @Test
    @DisplayName("举报 R3：同内容同理由重复举报 → 幂等返回既有举报")
    void reportIdempotentSameReason() {
        when(db.find(contains("FROM post_reports"), eq(POST), eq(UID), isNull()))
            .thenReturn(Optional.of(Map.of("id", REPORT, "reason", "内容违规", "state", "OPEN")));

        Map<String, Object> result = (Map<String, Object>) interactions.report(POST, Map.of("reason", "内容违规"));

        assertEquals(REPORT, result.get("id"));
        assertEquals("OPEN", result.get("state"));
        verify(db, never()).run(contains("INSERT INTO post_reports"), any(Object[].class));
    }

    @Test
    @DisplayName("举报 R4：同内容不同理由 → 409 冲突")
    void reportConflictDifferentReason() {
        when(db.find(contains("FROM post_reports"), eq(POST), eq(UID), isNull()))
            .thenReturn(Optional.of(Map.of("id", REPORT, "reason", "旧理由", "state", "OPEN")));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> interactions.report(POST, Map.of("reason", "新理由")));
        assertEquals(409, problem.status);
        assertEquals("该内容已有你的举报记录", problem.getMessage());
    }

    @Test
    @DisplayName("举报 R5：班级关闭举报 → 409")
    void reportRejectsWhenDisabled() {
        when(policy.settings()).thenReturn(settings(true, true, false, true, true));

        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> interactions.report(POST, Map.of("reason", "内容违规")));
        assertEquals(409, problem.status);
        assertEquals("本班暂未开放举报", problem.getMessage());
    }

    @Test
    @DisplayName("举报 R6：reason 空白 → 400")
    void reportRejectsBlankReason() {
        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> interactions.report(POST, Map.of("reason", "  ")));
        assertEquals(400, problem.status);
    }

    // ─── 课程标签 courses / 开关读取 settings ───

    @Test
    @DisplayName("课程标签 C1：读取可见成果的去重课程标签")
    void coursesReturnsDistinctLabels() {
        when(db.list(contains("SELECT DISTINCT p.course"), eq(CID), eq(UID)))
            .thenReturn(List.of(Map.of("course", "语文"), Map.of("course", "数学")));

        assertEquals(List.of("语文", "数学"), interactions.courses());
    }

    @Test
    @DisplayName("开关读取 S1：透传 policy.settings()")
    void settingsDelegatesToPolicy() {
        SocialPolicy.Settings expected = settings(true, false, true, false, true);
        when(policy.settings()).thenReturn(expected);

        assertEquals(expected, interactions.settings());
    }
}
