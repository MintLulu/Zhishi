package cn.zhishi.common;

import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {
    private final Store db;

    public HealthController(Store db) { this.db = db; }

    /** Liveness only: the process and HTTP stack are responding. */
    @GetMapping("/api/v1/health")
    public Map<String, String> health() {
        return Map.of("status", "ok");
    }

    /** Readiness: the API can reach the database used by the application. */
    @GetMapping("/api/v1/ready")
    public ResponseEntity<Map<String, String>> ready() {
        try {
            db.row("SELECT 1 AS ready");
            return ResponseEntity.ok(Map.of("status", "ready"));
        } catch (DataAccessException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("status", "not_ready"));
        }
    }
}
