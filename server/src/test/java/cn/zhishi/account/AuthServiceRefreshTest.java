package cn.zhishi.account;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import cn.zhishi.common.AccountLockout;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class AuthServiceRefreshTest {
    @Test
    void reusedRefreshRevokesEverySessionForThatUser() {
        Store db = mock(Store.class);
        when(db.find(contains("refresh_digest"), any())).thenReturn(Optional.of(Map.of(
            "id", "sess-1", "user_id", "user-1", "revoked", true)));
        AuthService auth = new AuthService(db, new BCryptPasswordEncoder(), null, new AccountLockout(), 15, 7);
        ApiProblem error = assertThrows(ApiProblem.class, () -> auth.refresh(Map.of("refreshToken", "stolen-refresh")));
        assertEquals(401, error.status);
        assertEquals("TOKEN_REUSED", error.code);
        verify(db).run(contains("UPDATE auth_session SET revoked=TRUE WHERE user_id=?"), eq("user-1"));
        verify(db, never()).run(contains("INSERT INTO auth_session"), any(), any(), any(), any(), any(), any());
    }

    @Test
    void unknownRefreshDoesNotEnumerateSessions() {
        Store db = mock(Store.class);
        when(db.find(contains("refresh_digest"), any())).thenReturn(Optional.empty());
        AuthService auth = new AuthService(db, new BCryptPasswordEncoder(), null, new AccountLockout(), 15, 7);
        ApiProblem error = assertThrows(ApiProblem.class, () -> auth.refresh(Map.of("refreshToken", "missing")));
        assertEquals("TOKEN_EXPIRED", error.code);
        verify(db, never()).run(anyString(), any());
    }
}
