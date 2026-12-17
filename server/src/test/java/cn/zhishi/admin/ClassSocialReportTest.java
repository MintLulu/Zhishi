package cn.zhishi.admin;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import cn.zhishi.moderation.SensitiveWords;
import cn.zhishi.social.Circle;
import cn.zhishi.social.Notices;
import cn.zhishi.social.SocialPolicy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ClassSocialReportTest {
    private static final String CLASS_ID = "00000000-0000-0000-0000-000000000010";
    private static final String TEACHER = "00000000-0000-0000-0000-000000000020";
    private static final String REPORTER = "00000000-0000-0000-0000-000000000030";
    private static final String POST = "00000000-0000-0000-0000-000000000040";
    private static final String REPORT = "00000000-0000-0000-0000-000000000050";

    private final Store db = mock(Store.class);
    private final Circle circle = mock(Circle.class);
    private final SocialPolicy policy = mock(SocialPolicy.class);
    private final Notices notices = mock(Notices.class);
    private ClassSocial social;

    @BeforeEach
    void setup() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(TEACHER, "TEACHER", "ACTIVE", false), null, List.of()));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(ClassScope.class.getName() + ".scope", CLASS_ID);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        social = new ClassSocial(new SensitiveWords(List.of("刷单返现")), db, circle, policy, notices);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void dismissStoresRejectedAndNotifiesReporter() {
        when(db.row(contains("SELECT p.id"), eq(REPORT), eq(CLASS_ID)))
            .thenReturn(Map.of("id", POST));
        Map<String, Object> report = new HashMap<>();
        report.put("reporter_id", REPORTER);
        report.put("publisher_id", TEACHER);
        report.put("comment_id", null);
        report.put("state", "OPEN");
        report.put("resolution", null);
        when(db.row(contains("SELECT reporter_id"), eq(REPORT), eq(POST))).thenReturn(report);

        social.resolve(REPORT, Map.of("action", "DISMISS", "reason", "复核后未发现违规内容"));

        verify(db).run(contains("UPDATE post_reports SET state=?"), eq("REJECTED"),
            eq("复核后未发现违规内容"), eq(TEACHER), eq(REPORT));
        verify(notices).report(REPORTER, REPORT, "复核后未发现违规内容");
        verifyNoInteractions(circle);
    }
}
