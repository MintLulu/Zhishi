package cn.zhishi.workspace;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.Store;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class SessionRevocationTest {
    @Test void missingOrConcurrentlyRevokedCurrentSessionCannotRevokeOtherDevices() {
        var db = mock(Store.class);
        for (String session : new String[]{null, "revoked-current"}) {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new CurrentUser("u", "ADMIN", "ACTIVE", false, session), null, List.of()));
            try {
                var error = assertThrows(cn.zhishi.common.ApiSupport.ApiProblem.class,
                    () -> new Preferences(db).revokeOtherSessions());
                assertEquals(401, error.status);
            } finally { SecurityContextHolder.clearContext(); }
        }
        verify(db, never()).run(anyString(), any(), any());
    }

    @Test void usesAuthenticatedSessionIdAndOnlyRevokesOwnOtherSessions() {
        var db = mock(Store.class);
        when(db.run(anyString(), eq("u"), eq("current-session"))).thenReturn(2);
        when(db.find(anyString(), eq("current-session"), eq("u"))).thenReturn(Optional.of(Map.of("id", "current-session")));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser("u", "TEACHER", "ACTIVE", false, "current-session"), null, List.of()));
        try {
            assertEquals(Map.of("revoked", 2), new Preferences(db).revokeOtherSessions());
            verify(db).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=? AND id<>? AND revoked=FALSE", "u", "current-session");
        } finally { SecurityContextHolder.clearContext(); }
    }
}
