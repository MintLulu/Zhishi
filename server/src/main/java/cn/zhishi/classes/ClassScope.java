package cn.zhishi.classes;

import cn.zhishi.account.CurrentUser;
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

    private Optional<String> membership(CurrentUser user, String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        if ("SUPER_ADMIN".equals(user.role())) {
            return db.find("SELECT id FROM school_class WHERE id=? AND status='ACTIVE'", id)
                .map(row -> (String) row.get("id"));
        }
        if ("ADMIN".equals(user.role())) {
            // 普通管理员只能访问被分配的班级（admin_class 多对多授权）
            return db.find("""
                SELECT c.id FROM school_class c JOIN admin_class ac ON ac.class_id=c.id
                WHERE c.id=? AND c.status='ACTIVE' AND ac.admin_id=?
                """, id, user.id()).map(row -> (String) row.get("id"));
        }
        return db.find("""
            SELECT c.id FROM school_class c JOIN class_membership m ON m.class_id=c.id
            WHERE c.id=? AND c.status='ACTIVE' AND m.user_id=? AND m.state='ACTIVE'
            """, id, user.id()).map(row -> (String) row.get("id"));
    }

    public static String currentClass() {
        return selectedClass().orElseThrow(() -> new ApiProblem(403, "CLASS_ACCESS_DENIED", "请先加入或选择班级"));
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
                String selected = request.getHeader(HEADER);
                if (selected != null && !selected.isBlank()) {
                    selected = selected.strip();
                    require(selected);
                    request.setAttribute(SCOPE, selected);
                    return true;
                }
                var first = "SUPER_ADMIN".equals(user.role())
                    ? db.find("SELECT id FROM school_class WHERE status='ACTIVE' ORDER BY created_at,id LIMIT 1")
                    : "ADMIN".equals(user.role())
                        ? db.find("""
                            SELECT c.id FROM school_class c JOIN admin_class ac ON ac.class_id=c.id
                            WHERE ac.admin_id=? AND c.status='ACTIVE'
                            ORDER BY c.name,c.id LIMIT 1
                            """, user.id())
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
              "/api/v1/auth/**",
              "/api/v1/users/me",
              "/api/v1/profile",
              "/api/v1/classes/**"
          );
    }
}
