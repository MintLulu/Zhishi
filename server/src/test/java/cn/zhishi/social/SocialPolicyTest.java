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
 * 学习圈子模块 白盒测试（基本路径法）——{@link SocialPolicy} 班级开关与可见性守卫。
 *
 * <p>{@code settings()} 读取班级「点赞 / 评论 / 举报 / 发布 / 收藏」开关（未配置时默认全开）；
 * {@code lockVisible()} 锁定班级与成果后返回成果作者；{@code flag()} 校验布尔入参；
 * {@code optionalId()} 可选 UUID 入参（空则 null、非法则 400）。
 *
 * <pre>
 * 方法           V(G)  独立路径  测试用例
 * settings         2  P1..P2   settingsReadsClassFlags、settingsDefaultsAllEnabledWhenClassMissing
 * lockVisible      1  L1       lockVisibleReturnsPostOwner
 * flag             2  F1..F2   flagAcceptsBoolean、flagRejectsNonBoolean
 * optionalId       3  O1..O3   optionalIdReturnsNullForAbsent、optionalIdReturnsIdentifierForPresent、optionalIdRejectsInvalidUuid
 * </pre>
 */
class SocialPolicyTest {
    private static final String CID = "00000000-0000-0000-0000-000000000010";
    private static final String UID = "00000000-0000-0000-0000-000000000030";
    private static final String POST = "00000000-0000-0000-0000-000000000040";

    private final Store db = mock(Store.class);
    private final SocialPolicy policy = new SocialPolicy(db);

    @BeforeEach
    void login() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(UID, "STUDENT", "ACTIVE", false), null, List.of()));
        var request = new MockHttpServletRequest();
        request.setAttribute(ClassScope.class.getName() + ".scope", CID);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("settings P1：班级已配置开关 → 按位返回 likes/comments/reports/publish/bookmarks")
    void settingsReadsClassFlags() {
        when(db.find(contains("likes_enabled"), eq(CID))).thenReturn(Optional.of(Map.of(
            "likes_enabled", false, "comments_enabled", true, "reports_enabled", false,
            "publish_enabled", true, "bookmarks_enabled", false)));

        SocialPolicy.Settings s = policy.settings();

        assertFalse(s.likesEnabled());
        assertTrue(s.commentsEnabled());
        assertFalse(s.reportsEnabled());
        assertTrue(s.publishEnabled());
        assertFalse(s.bookmarksEnabled());
    }

    @Test
    @DisplayName("settings P2：班级无配置 → 默认五项全开")
    void settingsDefaultsAllEnabledWhenClassMissing() {
        when(db.find(anyString(), eq(CID))).thenReturn(Optional.empty());

        SocialPolicy.Settings s = policy.settings();

        assertTrue(s.likesEnabled() && s.commentsEnabled() && s.reportsEnabled()
            && s.publishEnabled() && s.bookmarksEnabled());
    }

    @Test
    @DisplayName("lockVisible L1：锁定班级与公开成果 → 返回成果作者 owner_id")
    void lockVisibleReturnsPostOwner() {
        when(db.row(contains("FROM school_class"), eq(CID))).thenReturn(Map.of("id", CID));
        when(db.row(contains("SELECT p.owner_id"), eq(POST), eq(CID))).thenReturn(Map.of("owner_id", UID));

        assertEquals(UID, policy.lockVisible(POST).get("owner_id"));
    }

    @Test
    @DisplayName("flag F1：布尔入参 → 原样返回")
    void flagAcceptsBoolean() {
        assertTrue(SocialPolicy.flag(Map.of("enabled", true), "enabled"));
        assertFalse(SocialPolicy.flag(Map.of("enabled", false), "enabled"));
    }

    @Test
    @DisplayName("flag F2：非布尔入参 → 400")
    void flagRejectsNonBoolean() {
        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> SocialPolicy.flag(Map.of("enabled", "yes"), "enabled"));
        assertEquals(400, problem.status);
        assertEquals("enabled 需要布尔值", problem.getMessage());
    }

    @Test
    @DisplayName("optionalId O1：字段缺失 → null")
    void optionalIdReturnsNullForAbsent() {
        assertNull(SocialPolicy.optionalId(Map.of(), "commentId"));
    }

    @Test
    @DisplayName("optionalId O2：字段为合法 UUID → 原样返回")
    void optionalIdReturnsIdentifierForPresent() {
        assertEquals(POST, SocialPolicy.optionalId(Map.of("commentId", POST), "commentId"));
    }

    @Test
    @DisplayName("optionalId O3：字段非 UUID → 400")
    void optionalIdRejectsInvalidUuid() {
        Api.Problem problem = assertThrows(Api.Problem.class,
            () -> SocialPolicy.optionalId(Map.of("commentId", "not-a-uuid"), "commentId"));
        assertEquals(400, problem.status);
        assertEquals("commentId 格式无效", problem.getMessage());
    }
}
