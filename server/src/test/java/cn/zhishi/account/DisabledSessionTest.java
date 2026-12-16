package cn.zhishi.account;

import cn.zhishi.common.Store;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DisabledSessionTest {
    @Test void authenticateRequiresActiveUnrevokedSession() {
        Store db = mock(Store.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.encode(anyString())).thenReturn("hash");
        when(db.find(anyString(), any())).thenReturn(Optional.empty());
        var auth = new AuthService(db, encoder, null, mock(cn.zhishi.common.AccountLockout.class), 15, 7);
        assertTrue(auth.authenticate("access-token").isEmpty());
        verify(db).find(argThat(sql ->
            sql.contains("u.status='ACTIVE'") && sql.contains("s.revoked=FALSE") && sql.contains("s.access_digest=?")),
            any());
    }

    @Test void disableStudentRevokesSessionsImmediately() {
        Store db = mock(Store.class);
        var scope = mock(cn.zhishi.classes.ClassScope.class);
        var admin = new cn.zhishi.admin.Admin(db, scope, mock(cn.zhishi.learning.Materials.class), mock(cn.zhishi.account.CredentialsIssuer.class));
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                new CurrentUser("admin-1","ADMIN","ACTIVE",false), null, java.util.List.of()));
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute(cn.zhishi.classes.ClassScope.class.getName() + ".scope",
            "00000000-0000-0000-0000-000000000010");
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
            new org.springframework.web.context.request.ServletRequestAttributes(request));
        try {
            when(db.row(contains("role='STUDENT'"), any(), any())).thenReturn(Map.of("status", "ACTIVE"));
            admin.toggle("00000000-0000-0000-0000-000000000030", Map.of("enabled", false, "reason", "违规"));
            verify(db).run("UPDATE app_user SET status=? WHERE id=?", "DISABLED",
                "00000000-0000-0000-0000-000000000030");
            verify(db).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?",
                "00000000-0000-0000-0000-000000000030");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }
}
