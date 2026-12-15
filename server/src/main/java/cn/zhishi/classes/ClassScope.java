package cn.zhishi.classes;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.RequestPaths;
import cn.zhishi.common.Store;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Optional;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import static cn.zhishi.account.AuthController.current;
import static cn.zhishi.common.ApiSupport.*;

@Configuration
public class ClassScope implements WebMvcConfigurer {
    public static final String HEADER = "X-Class-Id";
    private static final String SCOPE = ClassScope.class.getName() + ".scope";
    private final Store db;

    public ClassScope(Store db) { this.db = db; }

    public void require(String id) {
        if (!permits(current(), id)) {
            throw new ApiProblem(403, "CLASS_ACCESS_DENIED", "没有该班级的访问权限");
        }
    }

    public boolean permits(CurrentUser user, String id) {
        return membership(user, id).isPresent();
    }

    /** 管理详情可查看已禁用班级；不能用于写入或开始新的学习。 */
    public void requireReadable(String id) {
        if ("ADMIN".equals(current().role()) && id != null && !id.isBlank()
                && db.find("SELECT id FROM school_class WHERE id=? AND status<>'DELETED'", id).isPresent()) return;
        require(id);
    }

    private Optional<String> membership(CurrentUser user, String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        if ("ADMIN".equals(user.role())) {
            return db.find("SELECT id FROM school_class WHERE id=? AND status='ACTIVE'", id)
                .map(row -> (String) row.get("id"));
        }
        if ("TEACHER".equals(user.role())) {
            return db.find("""
                SELECT c.id FROM school_class c JOIN class_membership m ON m.class_id=c.id
                WHERE c.id=? AND c.status='ACTIVE' AND m.user_id=? AND m.state='ACTIVE'
                """, id, user.id()).map(row -> (String) row.get("id"));
        }
        return db.find("""
            SELECT c.id FROM school_class c JOIN class_membership m ON m.class_id=c.id
            WHERE c.id=? AND c.status='ACTIVE' AND m.user_id=? AND m.state='ACTIVE'
            """, id, user.id()).map(row -> (String) row.get("id"));
    }

    public static String currentClass() {
        return selectedClass().orElseThrow(() -> new ApiProblem(400, "MISSING_CLASS_ID", "请选择班级后再操作"));
    }

    public static Optional<String> selectedClass() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs
                && attrs.getRequest().getAttribute(SCOPE) instanceof String id) return Optional.of(id);
        return Optional.empty();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                var authentication = SecurityContextHolder.getContext().getAuthentication();
                if (authentication == null || !(authentication.getPrincipal() instanceof CurrentUser user)) return true;
                // 这些接口显式使用路径中的 classId，并在控制器内独立授权。
                // 不用全局选择头阻止超管查看或恢复禁用班级；AI和学习接口仍需ACTIVE作用域。
                String path = RequestPaths.withinContext(request);
                boolean explicitManagement = switch (request.getMethod()) {
                    case "GET" -> path.matches("/api/v1/admin/classes(?:/all|/[^/]+/(?:members|member-candidates|materials|knowledge-point-progress(?:/details)?))?");
                    case "POST" -> path.equals("/api/v1/admin/classes") || path.matches("/api/v1/admin/classes/[^/]+/members/batch");
                    case "PUT", "DELETE" -> path.matches("/api/v1/admin/classes/[^/]+");
                    default -> false;
                };
                if (explicitManagement) return true;
                String selected = request.getHeader(HEADER);
                if (selected != null && !selected.isBlank()) {
                    selected = selected.strip();
                    boolean managementSnapshot = "ADMIN".equals(user.role()) && "GET".equals(request.getMethod())
                        && path.matches("/api/v1/admin/(?:stats|activity|classroom|assignments|reports|announcements|settings|posts(?:/[^/]+)?)");
                    if (managementSnapshot) requireReadable(selected); else require(selected);
                    request.setAttribute(SCOPE, selected);
                    return true;
                }
                if (!"GET".equals(request.getMethod()) && !"HEAD".equals(request.getMethod())) {
                    return true;
                }
                var first = "ADMIN".equals(user.role())
                    ? db.find("SELECT id FROM school_class WHERE status='ACTIVE' ORDER BY created_at,id LIMIT 1")
                    : db.find("""
                        SELECT c.id FROM school_class c JOIN class_membership m ON m.class_id=c.id
                        WHERE m.user_id=? AND m.state='ACTIVE' AND c.status='ACTIVE'
                        ORDER BY m.joined_at,c.id LIMIT 1
                        """, user.id());
                first.ifPresent(row -> request.setAttribute(SCOPE, row.get("id")));
                return true;
            }
        }).addPathPatterns("/api/v1/**")
          .excludePathPatterns(
              "/api/v1/health",
              "/api/v1/ready",
              "/api/v1/auth/**",
              "/api/v1/users/me",
              "/api/v1/profile",
              "/api/v1/classes/**"
          );
    }
}
