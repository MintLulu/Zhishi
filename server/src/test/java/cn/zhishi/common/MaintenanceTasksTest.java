package cn.zhishi.common;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

class MaintenanceTasksTest {
    @Test
    void runAllSwallowsRuntimeExceptionsWithoutKillingScheduler() {
        var tasks = new MaintenanceTasks(new Store(null, null) {
            @Override
            public int run(String sql, Object... args) {
                throw new IllegalStateException("simulated db outage");
            }
        });
        assertDoesNotThrow(tasks::runAll);
    }

    @Test
    void runAllAlsoPurgesExpiredAiTransportChallenges() {
        var queries = new java.util.ArrayList<String>();
        var tasks = new MaintenanceTasks(new Store(null, null) {
            @Override
            public int run(String sql, Object... args) {
                queries.add(sql);
                return 1;
            }
        });
        assertDoesNotThrow(tasks::runAll);
        org.junit.jupiter.api.Assertions.assertEquals(4, queries.size());
        org.junit.jupiter.api.Assertions.assertTrue(queries.get(0).contains("DELETE FROM auth_session"));
        org.junit.jupiter.api.Assertions.assertTrue(queries.get(1).contains("DELETE FROM images"));
        org.junit.jupiter.api.Assertions.assertTrue(queries.get(2).contains("p.state = 'WITHDRAWN'"));
        org.junit.jupiter.api.Assertions.assertTrue(queries.get(3).contains("DELETE FROM ai_settings_transport WHERE expires_at<=CURRENT_TIMESTAMP(3)"));
    }
}
