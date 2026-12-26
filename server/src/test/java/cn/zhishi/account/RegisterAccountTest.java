package cn.zhishi.account;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import cn.zhishi.common.AccountLockout;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class RegisterAccountTest {
    @Test
    void duplicateAccountIsRejectedWithConflict() {
        Store db = mock(Store.class);
        doThrow(new DuplicateKeyException("duplicate account"))
            .when(db).run(contains("INSERT INTO app_user"), any(), any(), any(), any());
        AuthService auth = new AuthService(db, new BCryptPasswordEncoder(4), null, mock(AccountLockout.class), 15, 7);

        ApiProblem error = assertThrows(ApiProblem.class, () -> auth.register(Map.of(
            "account", "Preview2026Ok",
            "displayName", "重复账号",
            "password", "Preview2026Ok"
        )));

        assertEquals(409, error.status);
        assertEquals("ACCOUNT_EXISTS", error.code);
    }
}
