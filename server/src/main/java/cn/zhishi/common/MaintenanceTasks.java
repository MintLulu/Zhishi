package cn.zhishi.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class MaintenanceTasks {
    private static final Logger log = LoggerFactory.getLogger(MaintenanceTasks.class);
    private final Store db;

    public MaintenanceTasks(Store db) {
        this.db = db;
    }

    @Scheduled(
        fixedDelayString = "${app.cleanup-interval-ms:3600000}",
        initialDelayString = "${app.cleanup-initial-delay-ms:60000}"
    )
    public void runAll() {
        try {
            int sessions = purgeExpiredSessions();
            int orphans = purgeOrphanImages();
            int withdrawn = purgeDisposableWithdrawnImages();
            int aiTransports = db.run("DELETE FROM ai_settings_transport WHERE expires_at<=CURRENT_TIMESTAMP(3) LIMIT 500");
            if (sessions + orphans + withdrawn + aiTransports > 0) {
                log.info("Maintenance purged sessions={}, orphanImages={}, withdrawnImages={}, aiTransports={}", sessions, orphans, withdrawn, aiTransports);
            }
        } catch (RuntimeException ex) {
            log.warn("Scheduled cleanup iteration failed ({})", ex.getClass().getSimpleName());
        }
    }

    @Transactional
    public int purgeExpiredSessions() {
        return db.run("""
            DELETE FROM auth_session
            WHERE refresh_expires < CURRENT_TIMESTAMP(3)
               OR (revoked = TRUE AND created_at < CURRENT_TIMESTAMP(3) - INTERVAL 1 DAY)
            LIMIT 500
            """);
    }

    @Transactional
    public int purgeOrphanImages() {
        return db.run("""
            DELETE FROM images
            WHERE post_id IS NULL AND created_at < CURRENT_TIMESTAMP(3) - INTERVAL 1 DAY
            LIMIT 200
            """);
    }

    @Transactional
    public int purgeDisposableWithdrawnImages() {
        return db.run("""
            DELETE FROM images
            WHERE id IN (
                SELECT id FROM (
                    SELECT i.id
                    FROM images i JOIN posts p ON p.id = i.post_id
                    WHERE p.state = 'DELETED'
                      AND NOT EXISTS (SELECT 1 FROM audit a WHERE a.target_id = p.id AND a.action = 'POST_HIDE')
                      AND NOT EXISTS (SELECT 1 FROM post_reports r WHERE r.post_id = p.id)
                    LIMIT 200
                ) disposable
            )
            """);
    }
}
