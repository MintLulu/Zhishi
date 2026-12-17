package cn.zhishi.account;

import cn.zhishi.common.Store;
import cn.zhishi.common.ApiSupport.ApiProblem;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class AccountSessionTest {
    private final Store db = mock(Store.class);
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder(4);
    private final TransactionTemplate tx = mock(TransactionTemplate.class);
    private final AuthService auth = new AuthService(db, passwords, tx, mock(cn.zhishi.common.AccountLockout.class), 15, 7);

    @SuppressWarnings("unchecked")
    private void user(String role, boolean mustChange, String password) {
        var row = Map.<String,Object>of("id", "u", "role", role, "status", "ACTIVE", "password_hash", passwords.encode(password), "must_change_password", mustChange);
        when(db.require(anyString(), eq("u"))).thenReturn(row);
        doAnswer(call -> ((org.springframework.transaction.support.TransactionCallback<Object>) call.getArgument(0)).doInTransaction(null)).when(tx).execute(any());
    }

    @Test void defaultPasswordForcedTeacherAndAdminCanOmitOldPassword() {
        for (String role : List.of("TEACHER", "ADMIN")) {
            user(role, true, "12345678");
            var result = auth.changePassword("u", "session-current", Map.of("newPassword", "NewPassword123!", "confirmPassword", "NewPassword123!"));
            assertNotNull(result);
            assertEquals(Boolean.FALSE, result.get("loginRequired"));
        }
        // 改密保留当前会话，仅注销其他设备的会话
        verify(db, times(2)).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=? AND revoked=FALSE AND id<>?", "u", "session-current");
    }

    @Test void forcedChangeAllowsOmittingOldPasswordOnlyWhileFlagged() {
        for (String role : List.of("TEACHER", "STUDENT", "ADMIN")) {
            user(role, true, "RandomInitialSecret!");
            assertNotNull(auth.changePassword("u", "session-current", Map.of("newPassword", "NewPassword123!", "confirmPassword", "NewPassword123!")));
        }
        verify(db, times(3)).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=? AND revoked=FALSE AND id<>?", "u", "session-current");
        for (String role : List.of("TEACHER", "STUDENT", "ADMIN")) {
            user(role, false, "OldPassword123!");
            assertThrows(ApiProblem.class, () -> auth.changePassword("u", "session-current", Map.of("newPassword", "NewPassword123!", "confirmPassword", "NewPassword123!")));
        }
    }

    @Test void explicitWrongOldPasswordStillFailsDuringForcedFlow() {
        user("TEACHER", true, "12345678");
        var error = assertThrows(ApiProblem.class, () -> auth.changePassword("u", "session-current", Map.of("oldPassword", "incorrect", "newPassword", "NewPassword123!")));
        assertEquals("WRONG_OLD_PASSWORD", error.code);
    }

    @Test void normalPasswordChangeRequiresCorrectOldPasswordAndRevokesOtherSessions() {
        user("TEACHER", false, "OldPassword123!");
        var result = auth.changePassword("u", "session-current", Map.of("oldPassword", "OldPassword123!", "newPassword", "NewPassword123!", "confirmPassword", "NewPassword123!"));
        assertEquals(Boolean.FALSE, result.get("loginRequired"));
        verify(db).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=? AND revoked=FALSE AND id<>?", "u", "session-current");
    }

    @Test void missingSessionIdFallsBackToRevokingAllSessions() {
        user("STUDENT", false, "OldPassword123!");
        auth.changePassword("u", " ", Map.of("oldPassword", "OldPassword123!", "newPassword", "NewPassword123!", "confirmPassword", "NewPassword123!"));
        verify(db).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", "u");
    }

    @Test void refreshedRevokedSessionCannotReappearAfterWaitingForUserLock() {
        when(db.find(startsWith("SELECT user_id"), eq(Tokens.sha256("revoked-refresh"))))
            .thenReturn(Optional.of(Map.of("user_id", "u")));
        when(db.find(contains("SELECT s.id,s.user_id"), eq(Tokens.sha256("revoked-refresh"))))
            .thenReturn(Optional.empty());
        var error = assertThrows(ApiProblem.class, () -> auth.refresh(Map.of("refreshToken", "revoked-refresh")));
        assertEquals("TOKEN_EXPIRED", error.code);
        var order = inOrder(db);
        order.verify(db).find(startsWith("SELECT user_id"), eq(Tokens.sha256("revoked-refresh")));
        order.verify(db).row("SELECT id FROM app_user WHERE id=? FOR UPDATE", "u");
        order.verify(db).find(contains("SELECT s.id,s.user_id"), eq(Tokens.sha256("revoked-refresh")));
        verify(db, never()).run(startsWith("INSERT INTO auth_session"), any());
    }

    @Test void authenticateCarriesVerifiedSessionIdentity() {
        when(db.find(anyString(), eq(Tokens.sha256("access")))).thenReturn(Optional.of(Map.of("id", "u", "role", "TEACHER", "status", "ACTIVE", "must_change_password", false, "session_id", "session-current")));
        var current = auth.authenticate("access").orElseThrow();
        assertEquals("session-current", current.sessionId());
        verify(db).find(contains("s.id AS session_id"), eq(Tokens.sha256("access")));
    }
}
