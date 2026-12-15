package cn.zhishi.admin;

import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.sql.Timestamp;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import static cn.zhishi.account.AuthController.current;
import static cn.zhishi.common.ApiSupport.forbidden;
import static cn.zhishi.core.Api.*;

@RestController
@RequestMapping("/api/v1/admin/global/materials")
public class GlobalMaterials {
    private final Store db;
    private final TransactionTemplate transactions;

    public GlobalMaterials(Store db, PlatformTransactionManager transactionManager) {
        this.db=db;
        this.transactions=new TransactionTemplate(transactionManager);
    }

    @GetMapping
    public List<Map<String,Object>> list(@RequestParam(required=false) String classId,
                                         @RequestParam(required=false) String courseNo,
                                         @RequestParam(required=false) String name) {
        requireAdmin();
        var sql=new StringBuilder("""
            SELECT m.id,COALESCE(m.class_id,m.context_class_id) AS classId,s.name AS className,s.class_code AS classCode,
                   m.title,c.name AS courseName,c.course_no AS courseNo,v.version_no AS version,
                   v.id AS versionId,v.created_at AS versionCreatedAt
            FROM material m
            JOIN material_version v ON v.id=m.current_version_id
            JOIN course c ON c.id=COALESCE(v.course_id,m.course_id)
            LEFT JOIN school_class s ON s.id=COALESCE(m.class_id,m.context_class_id)
            WHERE m.source_type='TEACHER_CLASS' AND m.state<>'DELETED'
            """);
        var args=new ArrayList<Object>();
        if (classId!=null && !classId.isBlank()) {
            sql.append(" AND COALESCE(m.class_id,m.context_class_id)=?");
            args.add(identifier(classId,"classId"));
        }
        if (courseNo!=null && !courseNo.isBlank()) {
            sql.append(" AND c.course_no=?");
            args.add(text(courseNo,"courseNo",40,true));
        }
        if (name!=null && !name.isBlank()) {
            sql.append(" AND m.title LIKE ?");
            args.add("%"+text(name,"name",160,true)+"%");
        }
        sql.append(" ORDER BY v.created_at DESC,m.id");
        return db.list(sql.toString(),args.toArray()).stream().<Map<String,Object>>map(row->{
            var result=new LinkedHashMap<>(row);
            result.replaceAll((key,value)->value instanceof Timestamp time?time.toInstant().toString():value);
            return result;
        }).toList();
    }

    @PostMapping("/batch-delete")
    @ResponseStatus(HttpStatus.OK)
    public Map<String,Object> batchDelete(@RequestBody Map<String,Object> input) {
        requireAdmin();
        if (!(input.get("ids") instanceof List<?> submitted) || submitted.isEmpty() || submitted.size()>100)
            throw bad("材料列表数量须在 1 至 100 之间");
        String reason=str(input,"reason",500,true);
        var results=new ArrayList<Map<String,Object>>();
        var seen=new HashSet<String>();
        for (Object item:submitted) {
            String submittedId=item instanceof String id?id:"";
            String id;
            try {
                if (!(item instanceof String)) throw bad("材料 ID 列表无效");
                id=identifier(submittedId,"id");
                if (!seen.add(id)) throw conflict("材料 ID 重复");
            } catch (ApiProblem problem) {
                auditFailureSeparately(null,reason);
                results.add(result(submittedId,false,problem.getMessage()));
                continue;
            }
            results.add(deleteOneSeparately(id,reason));
        }
        return Map.of("items",results);
    }

    private Map<String,Object> deleteOneSeparately(String id,String reason) {
        try {
            return transactions.execute(status->deleteOne(id,reason));
        } catch (RuntimeException error) {
            auditFailureSeparately(id,reason);
            return result(id,false,"删除失败，请重试");
        }
    }

    private Map<String,Object> deleteOne(String id,String reason) {
        String classId=null;
        try {
            var material=db.row("""
                SELECT COALESCE(class_id,context_class_id) AS classId,source_type AS sourceType,state
                FROM material WHERE id=? FOR UPDATE
                """,id);
            classId=(String)material.get("classId");
            if (!"TEACHER_CLASS".equals(material.get("sourceType")))
                return auditedFailure(id,classId,reason,"仅支持删除班级材料");
            if ("DELETED".equals(material.get("state")))
                return auditedFailure(id,classId,reason,"材料已删除");
            int updated=db.run("UPDATE material SET state='DELETED' WHERE id=? AND state<>'DELETED'",id);
            if (updated!=1) return auditedFailure(id,classId,reason,"材料状态已变化，请刷新后重试");
            audit(id,classId,reason,"SUCCESS");
            return result(id,true,"删除成功");
        } catch (ApiProblem problem) {
            if (problem.status!=404) throw problem;
            return auditedFailure(id,classId,reason,"材料不存在");
        }
    }

    private Map<String,Object> auditedFailure(String id,String classId,String reason,String message) {
        audit(id,classId,reason,"FAILED");
        return result(id,false,message);
    }

    private void auditFailureSeparately(String id,String reason) {
        try {
            transactions.execute(status->{audit(id,null,reason,"FAILED"); return null;});
        } catch (RuntimeException error) {
            // An unlogged failure must abort the batch rather than look like a safe result.
            throw error;
        }
    }

    private void audit(String id,String classId,String reason,String result) {
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,?,?,?,?,?)",
            current().id(),"MATERIAL_DELETE","MATERIAL",id,reason,classId,result);
    }

    private Map<String,Object> result(String id,boolean success,String message) {
        return Map.of("id",id,"success",success,"message",message);
    }

    private void requireAdmin() {
        if (!"ADMIN".equals(current().role())) throw forbidden("仅超级管理员可管理全局材料");
    }
}
