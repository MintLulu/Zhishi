package cn.zhishi.learning;

import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;
import cn.zhishi.common.Store;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/library")
public class Library {
    private static final String COURSE = "SELECT id,title,description,archived FROM library_courses";
    private static final String CHAPTER = "SELECT id,title,archived FROM library_chapters";
    private final Store db;
    private final Materials materials;
    public Library(Store db,Materials materials) { this.db=db; this.materials=materials; }

    @GetMapping("/courses")
    public Object courses(@RequestParam(defaultValue="false") boolean archived) {
        return db.list("""
            SELECT c.id,c.title,c.description,c.archived,COUNT(DISTINCT m.id) AS totalMaterials,
                   COUNT(DISTINCT CASE WHEN r.id IS NOT NULL THEN m.id END) AS practicedMaterials
            FROM library_courses c
            LEFT JOIN library_chapters ch ON ch.course_id=c.id AND ch.archived=FALSE
            LEFT JOIN library_materials lm ON lm.chapter_id=ch.id
            LEFT JOIN material m ON m.id=lm.material_id AND m.state='ACTIVE' AND (m.owner_id=c.owner_id OR ((m.visibility='CLASS' OR m.class_shared) AND EXISTS (
                SELECT 1 FROM class_membership cm JOIN school_class sc ON sc.id=cm.class_id
                WHERE cm.user_id=c.owner_id AND cm.class_id=COALESCE(m.class_id,m.context_class_id)
                  AND cm.state='ACTIVE' AND sc.status='ACTIVE'
              )))
            LEFT JOIN material_version v ON v.material_id=m.id
            LEFT JOIN recitation r ON r.version_id=v.id AND r.user_id=c.owner_id AND r.state='COMPLETED' AND r.deleted=FALSE
            WHERE c.owner_id=? AND c.archived=?
            GROUP BY c.id,c.title,c.description,c.archived,c.created_at
            ORDER BY c.created_at DESC,c.id
            """,viewer().id(),archived).stream().map(row->db.booleans(row,"archived")).toList();
    }
    @PostMapping("/courses") @Transactional
    public Object createCourse(@RequestBody Map<String,Object> input) {
        String id=creationId(input), title=str(input,"title",80,true), description=str(input,"description",400,false);
        if(input.containsKey("id")) {
            var prior=db.find("SELECT id,owner_id,title,description FROM library_courses WHERE id=?",id);
            if(prior.isPresent()) {
                requireReplay(prior.get(),Map.of("owner_id",viewer().id(),"title",title,"description",description));
                return course(id,false,false);
            }
        }
        db.run("INSERT INTO library_courses(id,owner_id,title,description) VALUES(?,?,?,?)",
            id,viewer().id(),title,description);
        return course(id,false,false);
    }
    @GetMapping("/courses/{id}") @Transactional(readOnly=true)
    public Object details(@PathVariable String id) {
        var course=course(id,false,false);
        var chapters=db.list(CHAPTER+" WHERE course_id=? ORDER BY archived,created_at,id",id)
            .stream().map(row->db.booleans(row,"archived")).toList();
        var selected=db.list("""
            SELECT lm.chapter_id AS chapterId,lm.material_id AS id,
                   CASE WHEN v.id IS NOT NULL THEN v.title END AS title,
                   CASE WHEN v.id IS NOT NULL THEN v.version_no END AS version,
                   CASE WHEN v.id IS NOT NULL THEN lm.source END AS source,
                   (v.id IS NOT NULL) AS available
            FROM library_materials lm
            JOIN library_chapters ch ON lm.chapter_id=ch.id
            LEFT JOIN material m ON m.id=lm.material_id AND m.state='ACTIVE'
              AND (m.owner_id=? OR ((m.visibility='CLASS' OR m.class_shared) AND EXISTS (
                SELECT 1 FROM class_membership cm JOIN school_class sc ON sc.id=cm.class_id
                WHERE cm.user_id=? AND cm.class_id=COALESCE(m.class_id,m.context_class_id)
                  AND cm.state='ACTIVE' AND sc.status='ACTIVE'
              )))
            LEFT JOIN material_version v ON v.id=m.current_version_id AND v.material_id=m.id
            WHERE ch.course_id=?
            ORDER BY lm.created_at DESC,lm.material_id
            """,viewer().id(),viewer().id(),id).stream().map(this::materialAvailability).toList();
        var notes=db.list("""
            SELECT n.id,n.chapter_id AS chapterId,n.title,n.body,n.updated_at AS updated FROM library_entries n
            JOIN library_chapters ch ON ch.id=n.chapter_id WHERE n.kind='NOTE' AND ch.course_id=? ORDER BY n.updated_at DESC,n.id
            """,id);
        var cards=db.list("""
            SELECT c.id,c.chapter_id AS chapterId,c.title AS question,c.body AS answer,c.updated_at AS updated FROM library_entries c
            JOIN library_chapters ch ON ch.id=c.chapter_id WHERE c.kind='CARD' AND ch.course_id=? ORDER BY c.updated_at DESC,c.id
            """,id);
        var materialsByChapter=byChapter(selected);
        var notesByChapter=byChapter(notes);
        var cardsByChapter=byChapter(cards);
        chapters.forEach(ch -> {
            String key=(String)ch.get("id");
            ch.put("materials",materialsByChapter.getOrDefault(key,List.of()));
            ch.put("notes",notesByChapter.getOrDefault(key,List.of()));
            ch.put("cards",cardsByChapter.getOrDefault(key,List.of()));
        });
        course.put("chapters",chapters);
        return course;
    }
    private Map<String,List<Map<String,Object>>> byChapter(List<Map<String,Object>> rows) {
        return rows.stream().collect(Collectors.groupingBy(row -> (String)row.remove("chapterId")));
    }
    //update-begin---author:codex ---date:20261207  for：【F2】保留失效材料关联安全状态-----------
    private Map<String,Object> materialAvailability(Map<String,Object> row) {
        var material=new LinkedHashMap<String,Object>();
        material.put("chapterId",row.get("chapterId"));
        material.put("id",row.get("id"));
        boolean available=Store.bool(row.get("available"));
        material.put("available",available);
        if(available) {
            material.put("title",row.get("title"));
            material.put("version",row.get("version"));
            material.put("source",row.get("source"));
        }
        return material;
    }
    //update-end---author:codex ---date:20261207  for：【F2】保留失效材料关联安全状态-----------
    @PutMapping("/courses/{id}") @Transactional
    public Object updateCourse(@PathVariable String id,@RequestBody Map<String,Object> input) {
        course(id,true,false);
        db.run("UPDATE library_courses SET title=?,description=? WHERE id=?",
            str(input,"title",80,true),str(input,"description",400,false),id);
        return course(id,false,false);
    }
    @PutMapping("/courses/{id}/archive") @Transactional
    public Object archiveCourse(@PathVariable String id,@RequestBody Map<String,Object> input) {
        course(id,true,false);
        db.run("UPDATE library_courses SET archived=? WHERE id=?",archived(input),id);
        return course(id,false,false);
    }
    @DeleteMapping("/courses/{id}") @Transactional
    public Object deleteCourse(@PathVariable String id) {
        String owner=viewer().id();
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",owner);
        if(!Store.bool(course(id,true,false).get("archived"))) throw conflict("请先归档课程");
        var created=db.list("""
            SELECT m.id FROM library_chapters ch JOIN library_materials lm ON lm.chapter_id=ch.id
            JOIN material m ON m.id=lm.material_id
            WHERE ch.course_id=? AND lm.source='CREATED' AND m.owner_id=? AND m.source_type='STUDENT_PERSONAL'
            FOR UPDATE
            """,id,owner);
        db.run("UPDATE learning_tasks SET course_id=NULL,revision=revision+1 WHERE course_id=? AND owner_id=?",id,owner);
        db.run("DELETE FROM library_courses WHERE id=? AND owner_id=?",id,owner);
        for(var row:created) {
            db.run("""
                UPDATE material SET state='DELETED' WHERE id=? AND owner_id=?
                AND NOT EXISTS (SELECT 1 FROM library_materials WHERE material_id=material.id)
                """,row.get("id"),owner);
        }
        return ok();
    }

    @PostMapping("/courses/{id}/chapters") @Transactional
    public Object addChapter(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String chapter=creationId(input), title=str(input,"title",120,true);
        course(id,true,true);
        if(input.containsKey("id")) {
            var prior=db.find("SELECT id,course_id,title FROM library_chapters WHERE id=?",chapter);
            if(prior.isPresent()) {
                requireReplay(prior.get(),Map.of("course_id",id,"title",title));
                return db.booleans(db.row(CHAPTER+" WHERE id=?",chapter),"archived");
            }
        }
        db.run("INSERT INTO library_chapters(id,course_id,title) VALUES(?,?,?)",chapter,id,title);
        return db.booleans(db.row(CHAPTER+" WHERE id=?",chapter),"archived");
    }
    @PutMapping("/chapters/{id}") @Transactional
    public Object updateChapter(@PathVariable String id,@RequestBody Map<String,Object> input) {
        chapter(id,true);
        db.run("UPDATE library_chapters SET title=? WHERE id=?",str(input,"title",120,true),id);
        return db.booleans(db.row(CHAPTER+" WHERE id=?",id),"archived");
    }
    @PutMapping("/chapters/{id}/archive") @Transactional
    public Object archiveChapter(@PathVariable String id,@RequestBody Map<String,Object> input) {
        chapter(id,false);
        db.run("UPDATE library_chapters SET archived=? WHERE id=?",archived(input),id);
        return db.booleans(db.row(CHAPTER+" WHERE id=?",id),"archived");
    }
    @PostMapping("/chapters/{id}/import") @Transactional
    public Object importMaterial(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String request=input.containsKey("requestId")?identifier(input,"requestId"):null;
        if(request!=null) db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",viewer().id());
        var chapter=chapter(id,true);
        String signature=cn.zhishi.account.Security.digest(db.json(Arrays.asList(input.get("title"),input.get("content"),
            input.get("points"),input.get("parseMode"),input.get("source"),input.get("visibility"),input.get("classId"))));
        if(request!=null) {
            var prior=db.find("SELECT chapter_id,material_id,request_digest FROM library_imports WHERE owner_id=? AND request_id=?",
                viewer().id(),request);
            if(prior.isPresent()) {
                if(!id.equals(prior.get().get("chapter_id"))) throw conflict("请新建一个导入操作");
                if(!signature.equals(prior.get().get("request_digest"))) throw conflict("原导入已成功，请刷新后查看原材料，或重新打开导入窗口");
                return materials.detail((String)prior.get().get("material_id"));
            }
        }
        var fields=new HashMap<>(input);
        fields.put("course",chapter.get("courseTitle"));
        var material=materials.create(fields);
        db.run("INSERT INTO library_materials(chapter_id,material_id,source) VALUES(?,?,?)",
            id,material.get("id"),"CREATED");
        if(request!=null) db.run("INSERT INTO library_imports(owner_id,request_id,chapter_id,material_id,request_digest) VALUES(?,?,?,?,?)",
            viewer().id(),request,id,material.get("id"),signature);
        return material;
    }
    @PutMapping("/chapters/{id}/materials/{material}") @Transactional
    public Object attach(@PathVariable String id,@PathVariable String material) {
        chapter(id,true);
        var linked=db.row("""
            SELECT current_version_id AS versionId FROM material WHERE id=? AND state='ACTIVE' FOR UPDATE
            """,material);
        if (!materials.accessible((String)linked.get("versionId"))) throw missing();
        db.run("INSERT IGNORE INTO library_materials(chapter_id,material_id) VALUES(?,?)",id,material);
        return ok();
    }
    @DeleteMapping("/chapters/{id}/materials/{material}") @Transactional
    public Object detach(@PathVariable String id,@PathVariable String material) {
        chapter(id,true);
        db.run("DELETE FROM library_materials WHERE chapter_id=? AND material_id=?",id,material);
        return ok();
    }
    @PostMapping("/chapters/{id}/notes") @Transactional
    public Object addNote(@PathVariable String id,@RequestBody Map<String,Object> input) { return note(id,null,input); }
    @PutMapping("/chapters/{id}/notes/{item}") @Transactional
    public Object editNote(@PathVariable String id,@PathVariable String item,@RequestBody Map<String,Object> input) {return note(id,item,input);}
    @DeleteMapping("/chapters/{id}/notes/{item}") @Transactional
    public Object removeNote(@PathVariable String id,@PathVariable String item) { return deleteItem(id,item,"NOTE"); }
    @PostMapping("/chapters/{id}/cards") @Transactional
    public Object addCard(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String item=creationId(input);
        chapter(id,true);
        String question=str(input,"question",400,true), answer=str(input,"answer",4000,true);
        if(input.containsKey("id")) {
            var prior=db.find("SELECT id,chapter_id,title AS question,body AS answer FROM library_entries WHERE kind='CARD' AND id=?",item);
            if(prior.isPresent()) {
                requireReplay(prior.get(),Map.of("chapter_id",id,"question",question,"answer",answer));
                return db.row("SELECT id,title AS question,body AS answer,updated_at AS updated FROM library_entries WHERE kind='CARD' AND id=? AND chapter_id=?",item,id);
            }
        }
        db.run("INSERT INTO library_entries(id,chapter_id,title,body,kind) VALUES(?,?,?,?,'CARD')",item,id,question,answer);
        return db.row("SELECT id,title AS question,body AS answer,updated_at AS updated FROM library_entries WHERE kind='CARD' AND id=? AND chapter_id=?",item,id);
    }
    @PutMapping("/chapters/{id}/cards/{item}") @Transactional
    public Object editCard(@PathVariable String id,@PathVariable String item,@RequestBody Map<String,Object> input) {return card(id,item,input);}
    @DeleteMapping("/chapters/{id}/cards/{item}") @Transactional
    public Object removeCard(@PathVariable String id,@PathVariable String item) { return deleteItem(id,item,"CARD"); }

    private Object note(String chapter,String item,Map<String,Object> input) {
        chapter(chapter,true);
        String title=str(input,"title",120,true), body=str(input,"body",12000,true);
        if(item==null) {
            item=uuid();
            db.run("INSERT INTO library_entries(id,chapter_id,title,body,kind) VALUES(?,?,?,?,'NOTE')",item,chapter,title,body);
        } else {
            db.row("SELECT id FROM library_entries WHERE kind='NOTE' AND id=? AND chapter_id=? FOR UPDATE",item,chapter);
            db.run("UPDATE library_entries SET title=?,body=? WHERE kind='NOTE' AND id=?",title,body,item);
        }
        return db.row("SELECT id,title,body,updated_at AS updated FROM library_entries WHERE kind='NOTE' AND id=? AND chapter_id=?",item,chapter);
    }
    private Object card(String chapter,String item,Map<String,Object> input) {
        chapter(chapter,true);
        String question=str(input,"question",400,true), answer=str(input,"answer",4000,true);
        if(item==null) {
            item=uuid();
            db.run("INSERT INTO library_entries(id,chapter_id,title,body,kind) VALUES(?,?,?,?,'CARD')",item,chapter,question,answer);
        } else {
            db.row("SELECT id FROM library_entries WHERE kind='CARD' AND id=? AND chapter_id=? FOR UPDATE",item,chapter);
            db.run("UPDATE library_entries SET title=?,body=? WHERE kind='CARD' AND id=?",question,answer,item);
        }
        return db.row("SELECT id,title AS question,body AS answer,updated_at AS updated FROM library_entries WHERE kind='CARD' AND id=? AND chapter_id=?",item,chapter);
    }
    private Object deleteItem(String chapter,String item,String table) {
        chapter(chapter,true);
        db.run("DELETE FROM library_entries WHERE id=? AND chapter_id=? AND kind=?",item,chapter,table);
        return ok();
    }
    private String creationId(Map<String,Object> input) {
        if(!input.containsKey("id")) return uuid();
        String id=identifier(input,"id");
        // Serialize client-ID creates for this owner for the whole transaction, including first inserts.
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",viewer().id());
        return id;
    }
    private void requireReplay(Map<String,Object> prior,Map<String,Object> expected) {
        if(expected.entrySet().stream().anyMatch(entry->!Objects.equals(prior.get(entry.getKey()),entry.getValue())))
            throw conflict("此创建操作已用于其他内容，请使用新的 id");
    }
    private Map<String,Object> course(String id,boolean lock,boolean active) {
        return db.booleans(db.row(COURSE+" WHERE id=? AND owner_id=?"+(active?" AND archived=FALSE":"")+(lock?" FOR UPDATE":""),
            id,viewer().id()),"archived");
    }
    private Map<String,Object> chapter(String id,boolean active) {
        return db.row("""
            SELECT ch.id,ch.title,c.title AS courseTitle FROM library_chapters ch JOIN library_courses c ON c.id=ch.course_id
            WHERE ch.id=? AND c.owner_id=? AND c.archived=FALSE
            """+(active?" AND ch.archived=FALSE":"")+" FOR UPDATE",id,viewer().id());
    }
    private boolean archived(Map<String,Object> input) {
        if(input.get("archived") instanceof Boolean value) return value;
        throw bad("请选择归档状态");
    }
}
