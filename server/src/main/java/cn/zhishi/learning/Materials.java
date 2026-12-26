package cn.zhishi.learning;

import cn.zhishi.classes.ClassScope;
import cn.zhishi.material.KnowledgePointParser;
import cn.zhishi.material.ParseStatus;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.sql.Timestamp;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static cn.zhishi.account.AuthController.current;
import static cn.zhishi.account.Security.digest;
import static cn.zhishi.core.Api.*;

@RestController
@RequestMapping("/api/v1")
public class Materials {
    private static final String SELECT = """
        SELECT m.id,COALESCE(m.class_id,m.context_class_id) AS classId,m.created_by AS ownerId,m.source_type AS sourceType,
               CASE WHEN m.class_shared THEN 'CLASS' WHEN m.visibility='PRIVATE' THEN 'OWNER_AND_TEACHERS' ELSE m.visibility END AS visibility,m.state AS materialState,m.current_version_id AS currentVersionId,m.state='ARCHIVED' AS archived,
               u.display_name AS ownerDisplayName, m.created_at AS createdAt,
               v.id AS versionId,v.version_no AS versionNo,v.version_no AS version,v.title,c.id AS courseId,c.name AS course,c.course_no AS courseNo,
               v.extracted_text AS content,v.checksum,v.parse_mode AS parseMode,
               v.parse_status AS parseStatus,v.created_at AS created
        FROM material m JOIN material_version v ON v.material_id=m.id
        JOIN app_user u ON u.id=m.created_by JOIN course c ON c.id=COALESCE(v.course_id,m.course_id)
        """;
    private final Store db;
    private final ClassScope scope;
    private final KnowledgePointParser parser;
    public Materials(Store db, ClassScope scope, KnowledgePointParser parser) {
        this.db=db; this.scope=scope; this.parser=parser;
    }

    @GetMapping("/materials")
    public Object list(@RequestParam(required=false) String classId, @RequestParam(required=false) String sourceType,
                       @RequestParam(name="scope",required=false) String materialScope,
                       @RequestParam(defaultValue="false") boolean archived, @RequestParam(defaultValue="") String course,
                       @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int size) {
        boolean personal = "PERSONAL".equals(materialScope)
            || (classId == null && ClassScope.selectedClass().isEmpty() && current().student());
        String classroom = personal ? null : classId == null ? ClassScope.currentClass() : identifier(classId,"classId");
        if (!personal) scope.require(classroom);
        if (page < 1 || size < 1 || size > 100) throw bad("分页参数无效");
        var rows = classMaterials(classroom, sourceType, archived, course, false);
        long offset = (long)(page-1) * size;
        var items = rows.stream().skip(offset).limit(size).map(this::format).toList();
        return Map.of("items",items,"page",page,"size",size,"total",rows.size());
    }

    @GetMapping("/admin/materials")
    public Object adminList(@RequestParam(defaultValue="") String course) {
        return classMaterials(ClassScope.currentClass(),"TEACHER_CLASS",false,course,true)
            .stream().map(this::format).toList();
    }

    public List<Map<String,Object>> classroomMaterials(String classId) {
        return classMaterials(classId,"TEACHER_CLASS",false,"",true).stream().map(this::format).toList();
    }

    private List<Map<String,Object>> classMaterials(String classId, String sourceType, boolean archived, String course, boolean management) {
        var filter=new StringBuilder(" WHERE v.id=m.current_version_id AND m.state<>'DELETED' ");
        var arguments=new ArrayList<Object>();
        if (classId == null) {
            filter.append(" AND m.owner_id=? ");
            arguments.add(current().id());
        } else {
            filter.append(" AND COALESCE(m.class_id,m.context_class_id)=? ");
            arguments.add(classId);
        }
        if (!management) {
            filter.append(" AND m.state=? ");
            arguments.add(archived ? "ARCHIVED" : "ACTIVE");
            // Class lists contain only materials shared with that class; personal lists remain owner-scoped.
            if (classId != null) filter.append(" AND (m.visibility='CLASS' OR m.class_shared) ");
            if ("STUDENT".equals(current().role()) && archived) {
                filter.append(" AND m.created_by=? ");
                arguments.add(current().id());
            }
        }
        if (sourceType != null && !sourceType.isBlank()) {
            filter.append(" AND m.source_type=? ");
            arguments.add(choice(Map.of("sourceType",sourceType),"sourceType","STUDENT_PERSONAL","TEACHER_CLASS"));
        }
        if (!course.isBlank()) {
            filter.append(" AND c.name=? ");
            arguments.add(text(course,"course",80,false));
        }
        return db.list(SELECT+filter+" ORDER BY v.created_at DESC,v.id",arguments.toArray());
    }

    @GetMapping("/materials/{id}")
    public Map<String,Object> detail(@PathVariable String id) {
        return format(readable(id,false));
    }

    @GetMapping({"/materials/{id}/versions","/admin/materials/{id}/versions"})
    public Object versions(@PathVariable String id) {
        readable(id,false);
        return db.list(SELECT+" WHERE m.id=? ORDER BY v.version_no DESC",id).stream().map(this::format).toList();
    }

    @GetMapping("/material-versions/{versionId}")
    public Map<String,Object> version(@PathVariable String versionId) {
        var row=db.row(SELECT+" WHERE v.id=?",versionId);
        checkRead(row);
        return format(row);
    }

    public Map<String,Object> version(String materialId,String versionId) {
        var row=version(versionId);
        if (!materialId.equals(row.get("id"))) throw missing();
        return row;
    }

    @PostMapping({"/materials","/admin/materials"})
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String,Object> create(@RequestBody Map<String,Object> input) {
        var user=current();
        boolean learner="STUDENT".equals(user.role());
        String source=input.containsKey("sourceType")
            ? choice(input,"sourceType","STUDENT_PERSONAL","TEACHER_CLASS")
            : learner ? "STUDENT_PERSONAL" : "TEACHER_CLASS";
        if (learner != source.equals("STUDENT_PERSONAL")) throw denied();
        String classId=input.get("classId") != null ? identifier(input,"classId")
            : learner ? ClassScope.selectedClass().orElse(null) : ClassScope.currentClass();
        if (classId != null) scope.require(classId);
        String visibility=input.containsKey("visibility")
            ? choice(input,"visibility","OWNER_AND_TEACHERS","CLASS")
            : learner ? "OWNER_AND_TEACHERS" : "CLASS";
        if (!learner && !"CLASS".equals(visibility)) throw bad("班级材料须对班级可见");
        if (learner && classId == null && "CLASS".equals(visibility)) throw bad("请先加入或选择班级");
        String id=uuid();
        String courseId=selectedCourse(input,classId);
        db.run("INSERT INTO material(id,created_by,owner_id,class_id,context_class_id,course_id,title,source_type,visibility,class_shared) VALUES(?,?,?,?,?,?,?,?,?,?)",
            id,user.id(),learner?user.id():null,learner?null:classId,classId,courseId,
            str(input,"title",160,true),source,learner?"PRIVATE":"CLASS",learner && "CLASS".equals(visibility));
        var created=append(id,1,"未分类",input,courseId);
        if (!learner) audit(classId,id,"MATERIAL_CREATE","版本 1");
        return created;
    }

    @PostMapping("/materials/{id}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String,Object> createVersion(@PathVariable String id,@RequestBody Map<String,Object> input) {
        return next(id,input);
    }

    @PutMapping({"/materials/{id}","/admin/materials/{id}"})
    @Transactional
    public Map<String,Object> legacyNewVersion(@PathVariable String id,@RequestBody Map<String,Object> input) {
        return next(id,input);
    }

    private Map<String,Object> next(String id,Map<String,Object> input) {
        editable(id);
        var previous=readable(id,false);
        String previousCourseId=(String)previous.get("courseId");
        String nextCourseId=previousCourseId;
        if (input.containsKey("courseId") || input.containsKey("courseName")) nextCourseId=selectedCourse(input,(String)previous.get("classId"));
        else if (input.containsKey("course") && !Objects.equals(str(input,"course",80,false),previous.get("course"))) nextCourseId=course(str(input,"course",80,false));
        if (input.containsKey("expectedVersionId") && input.containsKey("points")
                && !"AUTO".equals(input.get("parseMode"))
                && Objects.equals(input.get("title"),previous.get("title"))
                && Objects.equals(input.get("content"),previous.get("content"))
                && Objects.equals(nextCourseId,previousCourseId)
                && Objects.equals(input.get("points"),pointRows((String)previous.get("versionId")).stream()
                    .map(point->point.get("pointText")).toList())) return format(previous);
        if (input.containsKey("expectedVersionId")
                && !identifier(input,"expectedVersionId").equals(previous.get("versionId"))) {
            throw new ApiProblem(409,"VERSION_CONFLICT","请重新载入最新材料版本");
        }
        int number=((Number)previous.get("versionNo")).intValue()+1;
        var revision=append(id,number,(String)previous.get("course"),input,nextCourseId);
        if ("TEACHER_CLASS".equals(previous.get("sourceType"))) {
            audit((String)previous.get("classId"),id,"MATERIAL_VERSION","版本 "+number);
        }
        return revision;
    }

    private Map<String,Object> append(String id,int number,String previousCourse,Map<String,Object> input) {
        return append(id,number,previousCourse,input,course(input.containsKey("course") ? str(input,"course",80,false) : previousCourse));
    }

    private Map<String,Object> append(String id,int number,String previousCourse,Map<String,Object> input,String resolvedCourseId) {
        String title=str(input,"title",160,true);
        String body=str(input,"content",160000,true);
        String mode=input.containsKey("parseMode") ? choice(input,"parseMode","MANUAL","AUTO") : "MANUAL";
        String course=input.containsKey("course") ? str(input,"course",80,false) : previousCourse;
        var points=input.containsKey("points") ? strings(input,"points",100,500).stream().distinct().toList() : List.<String>of();
        String status=ParseStatus.READY.name();
        String origin="MANUAL";
        if (!points.isEmpty()) {
            mode="MANUAL";
        } else if ("AUTO".equals(mode)) {
            points=parser.parse(body).points();
            origin="AUTO";
            status=(points.isEmpty() ? ParseStatus.PROCESSING_FAILED : ParseStatus.AWAITING_CONFIRMATION).name();
        } else {
            status=ParseStatus.AWAITING_POINTS.name();
        }
        String versionId=uuid();
        db.run("""
            INSERT INTO material_version(id,material_id,version_no,title,extracted_text,checksum,parse_mode,parse_status,created_by,course_id)
            VALUES(?,?,?,?,?,?,?,?,?,?)
            """,versionId,id,number,title,body,digest(body),mode,status,current().id(),resolvedCourseId);
        for(int i=0;i<points.size();i++) {
            db.run("INSERT INTO knowledge_point(id,version_id,point_text,position_no,origin) VALUES(?,?,?,?,?)",
                uuid(),versionId,points.get(i),i+1,origin);
        }
        db.run("UPDATE material SET current_version_id=?,title=?,course_id=? WHERE id=?",versionId,title,resolvedCourseId,id);
        return detail(id);
    }

    @PatchMapping("/materials/{id}")
    @Transactional
    public Map<String,Object> metadata(@PathVariable String id,@RequestBody Map<String,Object> input) {
        var material=editable(id);
        String visibility=choice(input,"visibility","OWNER_AND_TEACHERS","CLASS");
        if ("TEACHER_CLASS".equals(material.get("source_type")) && !"CLASS".equals(visibility)) throw bad("班级材料须对班级可见");
        if ("STUDENT_PERSONAL".equals(material.get("source_type"))) {
            boolean shared = "CLASS".equals(visibility);
            String classId = (String)material.get("class_id");
            if (shared) {
                if (classId == null) classId = ClassScope.currentClass();
                scope.require(classId);
            }
            db.run("UPDATE material SET class_shared=?,context_class_id=? WHERE id=?",shared,classId,id);
        } else db.run("UPDATE material SET visibility='CLASS' WHERE id=?",id);
        return detail(id);
    }

    @PutMapping({"/materials/{id}/archive","/admin/materials/{id}/archive"})
    @Transactional
    public Object archive(@PathVariable String id,@RequestBody Map<String,Object> input) {
        var material=editable(id);
        if (!(input.get("archived") instanceof Boolean archived)) throw bad("请指定材料状态");
        if (db.run("UPDATE material SET state=? WHERE id=? AND state<>?",archived?"ARCHIVED":"ACTIVE",id,archived?"ARCHIVED":"ACTIVE")>0
                && "TEACHER_CLASS".equals(material.get("source_type"))) {
            audit((String)material.get("class_id"),id,"MATERIAL_VISIBILITY",archived?"归档":"恢复");
        }
        return detail(id);
    }

    @GetMapping("/material-versions/{versionId}/knowledge-points")
    public Object points(@PathVariable String versionId) {
        version(versionId);
        return Map.of("items",pointRows(versionId));
    }

    List<Map<String,Object>> pointRows(String versionId) {
        return db.list("""
            SELECT id,point_text AS pointText,position_no AS positionNo,origin FROM knowledge_point
            WHERE version_id=? ORDER BY position_no
            """,versionId);
    }

    @PutMapping("/material-versions/{versionId}/knowledge-points")
    @Transactional
    public Object replacePoints(@PathVariable String versionId,@RequestBody Map<String,Object> input) {
        var row=db.row("SELECT material_id FROM material_version WHERE id=?",versionId);
        editable((String)row.get("material_id"));
        db.row("SELECT id FROM material_version WHERE id=? FOR UPDATE",versionId);
        if (db.count("SELECT COUNT(*) FROM recitation WHERE version_id=?",versionId)>0) {
            throw new ApiProblem(409,"VERSION_IN_USE","此版本已关联复述，请先创建新版本");
        }
        if (!(input.get("items") instanceof List<?> submitted) || submitted.size()>100) throw bad("知识点列表无效");
        var old=new HashMap<String,String>();
        pointRows(versionId).forEach(point -> old.put((String)point.get("id"),(String)point.get("origin")));
        record Point(String id,String text,int position,String origin) {}
        var ids=new HashSet<String>();
        var positions=new HashSet<Integer>();
        var validated=new ArrayList<Point>();
        for (Object item:submitted) {
            if (!(item instanceof Map<?,?> point) || !(point.get("pointText") instanceof String pointText)
                    || !(point.get("positionNo") instanceof Integer position) || position<1 || position>submitted.size()
                    || !positions.add(position) || point.containsKey("origin")) throw bad("知识点内容或顺序有误");
            Object suppliedId=point.get("id");
            String id=suppliedId instanceof String existing?existing:uuid();
            if (!ids.add(id) || suppliedId!=null && !old.containsKey(id)) throw bad("知识点不属于当前版本");
            validated.add(new Point(id,text(pointText,"pointText",500,true),position,old.getOrDefault(id,"MANUAL")));
        }
        db.run("DELETE FROM knowledge_point WHERE version_id=?",versionId);
        for (var point:validated) {
            db.run("INSERT INTO knowledge_point(id,version_id,point_text,position_no,origin) VALUES(?,?,?,?,?)",
                point.id(),versionId,point.text(),point.position(),point.origin());
        }
        db.run("UPDATE material_version SET parse_status=?,parse_mode=CASE WHEN ? THEN 'MANUAL' ELSE parse_mode END WHERE id=?",
            validated.isEmpty()?"AWAITING_POINTS":"READY",
            validated.stream().noneMatch(point -> "AUTO".equals(point.origin())),versionId);
        return Map.of("items",pointRows(versionId));
    }

    @GetMapping("/material-versions/{versionId}/my-keywords")
    public Object terms(@PathVariable String versionId) {
        version(versionId);
        return Map.of("terms",words(versionId));
    }

    public List<String> words(String versionId) {
        if (!"STUDENT".equals(current().role())) throw denied();
        return db.list("SELECT term FROM student_keyword WHERE user_id=? AND version_id=? ORDER BY display_order IS NULL,display_order,created_at,id",
            current().id(),versionId).stream().map(row -> (String)row.get("term")).toList();
    }

    @PutMapping("/material-versions/{versionId}/my-keywords")
    @Transactional
    public Object replaceTerms(@PathVariable String versionId,@RequestBody Map<String,Object> input) {
        version(versionId);
        return Map.of("terms",saveTerms(versionId,strings(input,"terms",100,120)));
    }

    @GetMapping("/materials/{id}/keywords")
    public Object legacyKeywords(@PathVariable String id) {
        return Map.of("words",words((String)readable(id,false).get("versionId")));
    }

    @PutMapping("/materials/{id}/keywords")
    @Transactional
    public Object legacyKeywords(@PathVariable String id,@RequestBody Map<String,Object> input) {
        return Map.of("words",saveTerms((String)readable(id,false).get("versionId"),strings(input,"words",100,120)));
    }

    private List<String> saveTerms(String versionId,List<String> values) {
        if (!"STUDENT".equals(current().role())) throw denied();
        String owner=current().id();
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",owner);
        var terms=new LinkedHashMap<String,String>();
        for (var term:values) terms.putIfAbsent(term.toLowerCase(Locale.ROOT),term);
        db.run("DELETE FROM student_keyword WHERE user_id=? AND version_id=?",owner,versionId);
        int order=0;
        for (String term:terms.values()) {
            db.run("INSERT INTO student_keyword(id,user_id,version_id,term,display_order) VALUES(?,?,?,?,?)",uuid(),owner,versionId,term,order++);
        }
        return List.copyOf(terms.values());
    }

    private Map<String,Object> readable(String id,boolean lock) {
        var row=db.row(SELECT+" WHERE m.id=? AND v.id=m.current_version_id"+(lock?" FOR UPDATE OF m":""),id);
        checkRead(row);
        return row;
    }

    private void checkRead(Map<String,Object> row) {
        if (!canRead(row)) throw missing();
    }

    public boolean accessible(String versionId) {
        return db.find("""
            SELECT COALESCE(m.class_id,m.context_class_id) AS classId,m.created_by AS ownerId,
                   m.source_type AS sourceType,m.state AS materialState,
                   IF(m.class_shared,'CLASS',m.visibility) AS visibility
            FROM material_version v JOIN material m ON m.id=v.material_id WHERE v.id=?
            """,versionId).filter(this::canRead).isPresent();
    }

    private boolean canRead(Map<String,Object> row) {
        if ("DELETED".equals(row.get("materialState"))) return false;
        var user=current();
        if ("STUDENT_PERSONAL".equals(row.get("sourceType")) && user.id().equals(row.get("ownerId"))) return true;
        return "CLASS".equals(row.get("visibility")) && scope.permits(user,(String)row.get("classId"))
            && ("ACTIVE".equals(row.get("materialState")) || !user.student());
    }

    private Map<String,Object> editable(String id) {
        var user=current();
        var row=db.row("SELECT created_by AS uploader_id,COALESCE(class_id,context_class_id) AS class_id,source_type,state FROM material WHERE id=? FOR UPDATE",id);
        //update-begin---author:codex ---date:20261208  for：【F2】禁止编辑已删除材料-----------
        if ("DELETED".equals(row.get("state"))) throw missing();
        //update-end---author:codex ---date:20261208  for：【F2】禁止编辑已删除材料-----------
        if ("STUDENT_PERSONAL".equals(row.get("source_type")) && user.id().equals(row.get("uploader_id"))) return row;
        if (!scope.permits(user,(String)row.get("class_id"))) throw missing();
        if ("TEACHER_CLASS".equals(row.get("source_type"))
                && ("TEACHER".equals(user.role()) || "ADMIN".equals(user.role()))) return row;
        throw denied();
    }

    private String selectedCourse(Map<String,Object> input,String classId) {
        boolean hasId=input.containsKey("courseId");
        boolean hasName=input.containsKey("courseName");
        if (hasId && hasName) throw bad("课程 ID 和新课程名称只能选择一项");
        if (hasId) {
            String id=identifier(input,"courseId");
            if (current().student()) {
                return (String)db.row("SELECT id FROM course WHERE id=? AND status='ACTIVE' AND created_by=?",
                    id,current().id()).get("id");
            }
            return (String)db.row("""
                SELECT c.id FROM course c WHERE c.id=? AND c.status='ACTIVE'
                  AND (c.created_by=? OR EXISTS (
                    SELECT 1 FROM material m WHERE m.course_id=c.id AND m.class_id=?
                      AND m.source_type='TEACHER_CLASS' AND m.state<>'DELETED'
                  ))
                """,id,current().id(),classId).get("id");
        }
        if (hasName) return createCourse(str(input,"courseName",120,true));
        return course(input.containsKey("course") ? str(input,"course",80,false) : "未分类");
    }

    private String createCourse(String name) {
        for (int attempt=0;attempt<5;attempt++) {
            String id=uuid();
            String courseNo=UUID.randomUUID().toString().replace("-","").toUpperCase(Locale.ROOT);
            try {
                db.run("INSERT INTO course(id,course_no,name,created_by) VALUES(?,?,?,?)",id,courseNo,name,current().id());
                return id;
            } catch (DuplicateKeyException collision) {
                if (attempt==4) throw conflict("生成课程号失败，请重试");
            }
        }
        throw conflict("生成课程号失败，请重试");
    }

    private String course(String name) {
        String title=name.isBlank()?"未分类":name;
        String key=digest(current().id()+":"+title).substring(0,40);
        db.run("INSERT INTO course(id,course_no,name,created_by) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE name=name",
            uuid(),key,title,current().id());
        return (String)db.row("SELECT id FROM course WHERE course_no=?",key).get("id");
    }

    private void audit(String classId,String id,String action,String reason) {
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,?,?,?,?,'SUCCESS')",current().id(),action,"MATERIAL",id,reason,classId);
    }

    private ApiProblem denied() { return new ApiProblem(403,"FORBIDDEN","没有操作权限"); }

    private Map<String,Object> format(Map<String,Object> row) {
        var result=new LinkedHashMap<>(row);
        result.replaceAll((key,value) -> value instanceof Timestamp time ? time.toInstant().toString() : value);
        db.booleans(result, "archived");
        result.remove("materialState");
        result.put("points",pointRows((String)row.get("versionId")).stream().map(point->point.get("pointText")).toList());
        return result;
    }
}
