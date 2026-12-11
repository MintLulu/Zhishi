package cn.zhishi.workspace;

import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.common.ApiSupport.forbidden;
import static cn.zhishi.core.Api.*;
import cn.zhishi.common.Store;
import java.time.*;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class Classroom {
    private final Store db;
    public Classroom(Store db){this.db=db;}
    private static final String ASSIGNMENTS="""
        SELECT a.id,a.title,a.notes,DATE(a.due_at) AS due,IF(a.state='ACTIVE','VISIBLE',a.state) AS state,a.created_at AS created,
          CASE WHEN m.state='ACTIVE' THEN a.material_id ELSE NULL END AS materialId
        FROM class_assignments a LEFT JOIN material m ON m.id=a.material_id
        WHERE a.class_id=?
        """;
    @GetMapping("/admin/classroom")
    public Object classroom(){
        String cohort=viewer().cohort();
        String name=db.find("SELECT name AS display_name FROM school_class WHERE id=?",cohort)
            .map(row->(String)row.get("display_name")).orElse(cohort);
        return Map.of("cohort",cohort,"name",name,"students",db.count("SELECT COUNT(*) FROM class_membership cm JOIN app_user u ON u.id=cm.user_id WHERE cm.class_id=? AND u.role='STUDENT' AND cm.state='ACTIVE'",cohort));
    }
    @PutMapping("/admin/classroom") @Transactional
    public Object rename(@RequestBody Map<String,Object> input){
        if(!"ADMIN".equals(viewer().role()))throw forbidden("仅超级管理员可修改班级名称");
        String name=str(input,"name",80,true);
        String cohort=viewer().cohort();
        var before=db.find("SELECT name AS display_name FROM school_class WHERE id=? FOR UPDATE",cohort);
        if(before.isPresent()&&name.equals(before.get().get("display_name")))return classroom();
        db.run("UPDATE school_class SET name=? WHERE id=?",name,cohort);
        audit("CLASS_NAME_UPDATE",viewer().id(),name);
        return classroom();
    }
    @GetMapping("/admin/assignments")
    public Object adminList(){return list(true);}
    @GetMapping("/learning-plan/assignments")
    public Object studentList(){return list(false);}
    private Object list(boolean includeWithdrawn) {
        return db.list(ASSIGNMENTS+(includeWithdrawn?"":" AND a.state='ACTIVE'")+" ORDER BY a.due_at,a.created_at DESC",viewer().cohort());
    }
    @PostMapping("/admin/assignments") @Transactional
    public Object create(@RequestBody Map<String,Object> input){
        String cohort=viewer().cohort();
        String id=identifier(input,"id");
        String title=str(input,"title",140,true);
        String notes=str(input,"notes",1000,false);
        LocalDate due;
        try{due=LocalDate.parse(str(input,"due",10,true));}
        catch(DateTimeException ex){throw bad("截止日期无效");}
        if(due.getYear()<2000||due.getYear()>2100)throw bad("截止日期超出范围");
        String material=str(input,"materialId",36,false).isEmpty()?null:identifier(input,"materialId");
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",viewer().id());
        var prior=db.find("SELECT title,notes,DATE(due_at) AS due,material_id FROM class_assignments WHERE id=? AND class_id=? FOR UPDATE",id,cohort);
        if(prior.isPresent()){
            var row=prior.get();
            if(!title.equals(row.get("title"))||!notes.equals(row.get("notes"))||!due.toString().equals(row.get("due").toString())
                    ||!Objects.equals(material,row.get("material_id"))) throw conflict("任务编号已使用");
            return db.row(ASSIGNMENTS+" AND a.id=?",cohort,id);
        }
        if(material!=null)db.row("SELECT id FROM material WHERE id=? AND class_id=? AND source_type='TEACHER_CLASS' AND state='ACTIVE'",material,cohort);
        db.run("INSERT INTO class_assignments(id,class_id,author_id,title,notes,due_at,material_id) VALUES(?,?,?,?,?,?,?)",id,cohort,viewer().id(),title,notes,due,material);
        audit("ASSIGNMENT_CREATE",id,title);
        return db.row(ASSIGNMENTS+" AND a.id=?",cohort,id);
    }
    @DeleteMapping("/admin/assignments/{id}") @Transactional
    public Object withdraw(@PathVariable String id){
        db.row("SELECT id FROM class_assignments WHERE id=? AND class_id=? FOR UPDATE",id,viewer().cohort());
        if(db.run("UPDATE class_assignments SET state='WITHDRAWN' WHERE id=? AND class_id=? AND state='ACTIVE'",id,viewer().cohort())>0)
            audit("ASSIGNMENT_WITHDRAW",id,"撤回发布");
        return ok();
    }
    private void audit(String action,String subject,String reason){
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,?,?,?,?,'SUCCESS')",viewer().id(),action,"ASSIGNMENT",subject,reason,viewer().cohort());
    }
}
