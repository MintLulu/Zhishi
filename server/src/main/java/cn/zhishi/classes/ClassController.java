package cn.zhishi.classes;

import static cn.zhishi.common.ApiSupport.ok;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/classes")
public class ClassController {
    private final ClassService classes;
    public ClassController(ClassService classes) { this.classes = classes; }

    @GetMapping("/mine")
    public Map<String, Object> mine() { return ok(classes.mine()); }

    @PostMapping("/join")
    public Map<String, Object> join(@RequestBody Map<String, Object> input) { return ok(classes.join(input)); }
}
