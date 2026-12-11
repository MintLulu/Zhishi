package cn.zhishi.learning;

import cn.zhishi.common.Store;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/courses")
public class Courses {
    private final Store db;

    public Courses(Store db) { this.db=db; }

    @GetMapping
    public List<Map<String,Object>> list() {
        return db.list("SELECT id,name,course_no AS courseNo FROM course WHERE status='ACTIVE' ORDER BY name,course_no");
    }
}
