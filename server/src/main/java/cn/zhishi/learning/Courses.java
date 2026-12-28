package cn.zhishi.learning;

import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import static cn.zhishi.account.AuthController.current;

@RestController
@RequestMapping("/api/v1/courses")
public class Courses {
    private final Store db;

    public Courses(Store db) { this.db=db; }

    @GetMapping
    public List<Map<String,Object>> list() {
        if (current().student()) {
            return db.list("""
                SELECT c.id,c.name,c.course_no AS courseNo FROM course c
                WHERE c.status='ACTIVE' AND c.created_by=? ORDER BY c.name,c.course_no
                """,current().id());
        }
        String classId=ClassScope.currentClass();
        return db.list("""
            SELECT c.id,c.name,c.course_no AS courseNo FROM course c
            WHERE c.status='ACTIVE' AND (c.created_by=? OR EXISTS (
                SELECT 1 FROM material m WHERE m.course_id=c.id AND m.class_id=?
                  AND m.source_type='TEACHER_CLASS' AND m.state<>'DELETED'
            )) ORDER BY c.name,c.course_no
            """,current().id(),classId);
    }
}
