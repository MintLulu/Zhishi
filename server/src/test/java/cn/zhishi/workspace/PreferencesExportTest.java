package cn.zhishi.workspace;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.Store;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;

class PreferencesExportTest {
    @Test
    void exportsSkippedFirstRoundAndSupplementAsSeparateFieldsWithBooleanSeal() {
        var exported = export(row("", "补充说明了循环等待", "CHALLENGE", "F3_V02", 1));
        assertEquals("", exported.get("text"));
        assertEquals("补充说明了循环等待", exported.get("supplementBody"));
        assertEquals("CHALLENGE", exported.get("mode"));
        assertEquals("F3_V02", exported.get("flow"));
        assertEquals(Boolean.TRUE, exported.get("challengeSealed"));
        assertEquals(List.of("UNSURE"), exported.get("ratings"));
    }

    @Test
    void preservesOriginalFirstRoundInsteadOfReplacingOrConcatenatingSupplement() {
        var exported = export(row("首轮讲到了互斥", "补充讲到了循环等待", "CHALLENGE", "F3_V02", true));
        assertEquals("首轮讲到了互斥", exported.get("text"));
        assertEquals("补充讲到了循环等待", exported.get("supplementBody"));
        assertEquals(Boolean.TRUE, exported.get("challengeSealed"));
    }

    @Test
    void exportsLegacyAndHintRowsWithoutInventingSupplementOrSeal() {
        for (String flow : new String[]{null, "F3_V02"}) {
            var exported = export(row("原始提示模式正文", null, "HINT", flow, 0));
            assertEquals("原始提示模式正文", exported.get("text"));
            assertNull(exported.get("supplementBody"));
            assertEquals("HINT", exported.get("mode"));
            assertEquals(flow, exported.get("flow"));
            assertEquals(Boolean.FALSE, exported.get("challengeSealed"));
        }
    }

    private Map<String,Object> row(String text, String supplement, String mode, String flow, Object sealed) {
        var row = new LinkedHashMap<String,Object>();
        row.put("id", "recitation-owner");
        row.put("text", text);
        row.put("version_id", "version-1");
        row.put("state", "ASSESS");
        row.put("mode", mode);
        row.put("supplementBody", supplement);
        row.put("flow", flow);
        row.put("challengeSealed", sealed);
        return row;
    }

    @SuppressWarnings("unchecked")
    private Map<String,Object> export(Map<String,Object> jdbcRow) {
        // Keep Store.list/booleans real: MySQL can return BOOLEAN as numeric 0/1.
        var recitationSql = new AtomicReference<String>();
        var jdbc = new JdbcTemplate() {
            @Override public List<Map<String,Object>> queryForList(String sql, Object... args) {
                if (sql.contains("FROM recitation WHERE")) {
                    recitationSql.set(sql);
                    assertTrue(sql.contains("WHERE user_id=? AND deleted=FALSE"));
                    assertArrayEquals(new Object[]{"owner-1"}, args);
                    return List.of(jdbcRow);
                }
                if (sql.contains("FROM self_assessment")) {
                    assertArrayEquals(new Object[]{"recitation-owner"}, args);
                    return List.of(Map.of("recitation_id", "recitation-owner", "result", "UNSURE"));
                }
                return List.of();
            }
        };
        Map<String,Object> payload;
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser("owner-1", "STUDENT", "ACTIVE", false), null, List.of()));
        try {
            payload = (Map<String,Object>) new Preferences(new Store(jdbc, new ObjectMapper())).export();
        } finally {
            SecurityContextHolder.clearContext();
        }
        // A fixture with an omitted SQL projection must not silently pass mapping checks.
        String sql = recitationSql.get();
        assertNotNull(sql);
        assertTrue(sql.contains("body AS text"));
        assertTrue(sql.contains("supplement_body AS supplementBody"));
        assertTrue(sql.contains("f3_flow AS flow"));
        assertTrue(sql.contains("challenge_sealed AS challengeSealed"));
        assertTrue(sql.matches("(?s).*SELECT\\s+id,.*\\bmode\\b.*FROM recitation.*"));
        return ((List<Map<String,Object>>) payload.get("recitations")).getFirst();
    }
}
