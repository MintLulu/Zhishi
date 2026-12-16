package cn.zhishi.social;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import cn.zhishi.study.Studies;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CircleHideNoticeTest {
    private static final String CID = "00000000-0000-0000-0000-000000000010";
    private static final String ADMIN = "00000000-0000-0000-0000-000000000020";
    private static final String OWNER = "00000000-0000-0000-0000-000000000030";
    private static final String POST = "00000000-0000-0000-0000-000000000040";
    private static final String COMMENT = "00000000-0000-0000-0000-000000000050";

    private final Store db = mock(Store.class);
    private final Notices notices = mock(Notices.class);
    private Circle circle;

    @BeforeEach
    void setup() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(ADMIN, "TEACHER", "ACTIVE", false), null, List.of()));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(ClassScope.class.getName() + ".scope", CID);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        circle = new Circle(new cn.zhishi.moderation.SensitiveWords(java.util.List.of("刷单返现")), db, mock(Studies.class), mock(PostImages.class), mock(SocialPolicy.class),
            notices, mock(ClassScope.class), "Asia/Shanghai");
        when(db.run(anyString(), any(Object[].class))).thenReturn(1);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void hidePostNotifiesOwner() {
        when(db.row(contains("FROM posts"), eq(POST), eq(CID)))
            .thenReturn(Map.of("ownerId", OWNER, "state", "VISIBLE"));
        circle.hidePost(POST, Map.of("reason", "不当内容"));
        verify(notices, times(1)).moderation(OWNER, POST, null, "不当内容");
    }

    @Test
    void hidePostDoesNotNotifyWhenAlreadyHidden() {
        when(db.row(contains("FROM posts"), eq(POST), eq(CID)))
            .thenReturn(Map.of("ownerId", OWNER, "state", "HIDDEN"));
        circle.hidePost(POST, Map.of("reason", "不当内容"));
        verify(notices, never()).moderation(any(), any(), any(), any());
        verify(db, never()).run(contains("UPDATE posts"), any(), any(), any());
    }

    @Test
    void hideCommentNotifiesCommentOwner() {
        when(db.row(contains("SELECT post_id FROM comments"), eq(COMMENT)))
            .thenReturn(Map.of("post_id", POST));
        when(db.row(contains("FROM posts"), eq(POST), eq(CID))).thenReturn(Map.of("id", POST));
        when(db.row(contains("FROM comments"), eq(COMMENT), eq(POST)))
            .thenReturn(Map.of("ownerId", OWNER, "state", "VISIBLE"));
        circle.hideComment(COMMENT, Map.of("reason", "不当评论"));
        verify(notices, times(1)).moderation(OWNER, POST, COMMENT, "不当评论");
    }
}
