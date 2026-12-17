package cn.zhishi.common;

import cn.zhishi.learning.Recitations;
import cn.zhishi.social.PostImages;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import static org.junit.jupiter.api.Assertions.*;

class P0HardeningTest {
    @Test
    void storeBoolNormalizesJdbcNumericAndBooleanValues() {
        assertTrue(Store.bool(1L));
        assertTrue(Store.bool(1));
        assertTrue(Store.bool(Boolean.TRUE));
        assertFalse(Store.bool(0L));
        assertFalse(Store.bool(0));
        assertFalse(Store.bool(Boolean.FALSE));
        assertFalse(Store.bool(null));

        var row = new LinkedHashMap<String, Object>();
        row.put("archived", 0L);
        row.put("enabled", 1L);
        row.put("done", 1);
        new Store(null, null).booleans(row, "archived", "enabled", "done");
        assertEquals(Boolean.FALSE, row.get("archived"));
        assertEquals(Boolean.TRUE, row.get("enabled"));
        assertEquals(Boolean.TRUE, row.get("done"));
    }

    @Test
    void corruptImageBytesAreRejectedWith400InsteadOf500() {
        var fakePng = new MockMultipartFile(
            "file", "bad.png", "image/png",
            new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 13, 'I', 'H', 'D', 'R', 0, 0}
        );
        var error = assertThrows(ApiSupport.ApiProblem.class, () -> PostImages.read(fakePng));
        assertEquals(400, error.status);
    }

    @Test
    void blankRecitationBodyIsRejectedBeforeAssessment() {
        var error = assertThrows(ApiSupport.ApiProblem.class, () -> Recitations.ensureNonBlankBody("   \n\t  "));
        assertEquals(400, error.status);
        assertDoesNotThrow(() -> Recitations.ensureNonBlankBody("已复述核心概念"));
    }

    @Test
    void rateLimitConcatenatesMultipleForwardedHeaders() {
        var limit = new AuthAttemptLimit(1, "10.0.0.2");
        var first = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        first.setRemoteAddr("10.0.0.2");
        first.addHeader("X-Forwarded-For", "198.51.100.9");
        first.addHeader("X-Forwarded-For", "198.51.100.1");
        assertTrue(limit.preHandle(first, new MockHttpServletResponse(), null));

        var second = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        second.setRemoteAddr("10.0.0.2");
        second.addHeader("X-Forwarded-For", "198.51.100.1");
        var error = assertThrows(ApiSupport.ApiProblem.class, () -> limit.preHandle(second, new MockHttpServletResponse(), null));
        assertEquals(429, error.status);
    }

    @Test
    void oversizedOldPasswordIsRejectedInChangePassword() {
        var service = new cn.zhishi.account.AuthService(null, new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(), null, new AccountLockout(), 15, 7);
        var oversized = "a".repeat(73);
        var error = assertThrows(ApiSupport.ApiProblem.class,
            () -> service.changePassword("user-1", null, Map.of("oldPassword", oversized, "newPassword", "ValidPass123!")));
        assertEquals(400, error.status);
        assertTrue(oversized.getBytes(StandardCharsets.UTF_8).length > 72);
    }
}
