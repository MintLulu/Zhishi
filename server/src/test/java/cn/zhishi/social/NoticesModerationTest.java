package cn.zhishi.social;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import java.util.List;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class NoticesModerationTest {
    private static final String ADMIN = "00000000-0000-0000-0000-000000000020";
    private static final String OWNER = "00000000-0000-0000-0000-000000000030";
    private static final String POST = "00000000-0000-0000-0000-000000000040";
    private static final String COMMENT = "00000000-0000-0000-0000-000000000050";

    private final Store db = mock(Store.class);
    private final Notices notices = new Notices(db);

    @BeforeEach
    void setup() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(ADMIN, "TEACHER", "ACTIVE", false), null, List.of()));
        when(db.run(anyString(), any(Object[].class))).thenReturn(1);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void moderationInsertsPostNotice() {
        notices.moderation(OWNER, POST, null, "不当内容");
        verify(db).run(contains("'MODERATION'"), anyString(), eq(OWNER), eq(POST), isNull(), eq("你的成果已被下架"), eq("不当内容"));
    }

    @Test
    void moderationInsertsCommentNotice() {
        notices.moderation(OWNER, POST, COMMENT, "不当评论");
        verify(db).run(contains("'MODERATION'"), anyString(), eq(OWNER), eq(POST), eq(COMMENT), eq("你的评论已被下架"), eq("不当评论"));
    }

    @Test
    void moderationSkipsModeratorSelf() {
        notices.moderation(ADMIN, POST, null, "自检");
        verify(db, never()).run(anyString(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void listQueryIncludesModerationKind() {
        when(db.list(anyString(), any(), any(), any(), any(), any())).thenReturn(List.of());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(OWNER, "STUDENT", "ACTIVE", false), null, List.of()));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(ClassScope.class.getName() + ".scope", "00000000-0000-0000-0000-000000000010");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        notices.list();
        verify(db).list(contains("n.kind='MODERATION'"), eq(OWNER), any(), any(), any(), eq(OWNER));
    }
}
