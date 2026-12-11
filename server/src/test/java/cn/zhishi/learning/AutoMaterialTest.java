package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.material.LocalKnowledgePointParser;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;

class AutoMaterialTest {
    private static final String VERSION="11111111-1111-4111-8111-111111111111";
    private final MemoryStore db=new MemoryStore();
    private final ClassScope scope=new ClassScope(db) {
        @Override public boolean permits(CurrentUser user,String id) { return true; }
    };
    private final Materials materials=new Materials(db,scope,new LocalKnowledgePointParser()) {
        @Override public Map<String,Object> detail(String id) { return Map.of("id",id); }
    };
    @BeforeEach void login() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(new CurrentUser("owner","STUDENT","ACTIVE",false),null,List.of()));
    }
    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    private void append(String text,String mode,List<String> points) {
        ReflectionTestUtils.invokeMethod(materials,"append","material",1,"course",
            Map.of("title","测试材料","content",text,"parseMode",mode,"points",points));
    }
    @Test void autoRequiresConfirmationAndRetainsOrigins() {
        append("# 缓存工作原理\n- 数据复用策略\n- 空间换时间法","AUTO",List.of());
        assertEquals("AUTO",db.mode);
        assertEquals("AWAITING_CONFIRMATION",db.status);
        assertEquals(3,db.points.size());
        assertTrue(db.points.stream().allMatch(p->p.get("origin").equals("AUTO")));
        var items=db.points.stream().map(point->Map.of("id",point.get("id"),
            "pointText",point.get("pointText"),"positionNo",point.get("positionNo"))).toList();
        var ids=db.points.stream().map(p->p.get("id")).toList();
        materials.replacePoints(VERSION,Map.of("items",items));
        assertEquals("READY",db.status);
        assertEquals("AUTO",db.mode);
        assertEquals(ids,db.points.stream().map(p->p.get("id")).toList());
        assertTrue(db.points.stream().allMatch(p->p.get("origin").equals("AUTO")));
    }
    @Test void failedAutoCanBeManuallyRepaired() {
        append("??? ���","AUTO",List.of());
        assertEquals("PROCESSING_FAILED",db.status);
        assertTrue(db.points.isEmpty());
        materials.replacePoints(VERSION,Map.of("items",List.of(Map.of("pointText","手动补充概念","positionNo",1))));
        assertEquals("READY",db.status);
        assertEquals("MANUAL",db.mode);
        assertEquals("MANUAL",db.points.getFirst().get("origin"));
    }
    @Test void suppliedPointsRemainManualAndEmptyConfirmationClosesGate() {
        append("自动提取不得覆盖明确给出的手动知识点","AUTO",List.of("手动知识概念"));
        assertEquals("MANUAL",db.mode);
        assertEquals("READY",db.status);
        materials.replacePoints(VERSION,Map.of("items",List.of()));
        assertEquals("AWAITING_POINTS",db.status);
    }
    @Test void everyNonReadyStatusRejectsRecitation() {
        var recitations=new Recitations(db,materials,null,null,scope);
        for(String state:List.of("AWAITING_POINTS","PROCESSING","AWAITING_CONFIRMATION","PROCESSING_FAILED")) {
            db.status=state;
            var problem=assertThrows(ApiProblem.class,()->ReflectionTestUtils.invokeMethod(
                recitations,"createDraft","draft",Map.of("versionId",VERSION,"mode","HINT"),""));
            assertEquals(422,problem.status);
        }
    }
    //update-begin---author:codex ---date:20261207  for：【F2】拒绝读取已删除材料-----------
    @Test void deletedMaterialVersionIsRejectedButArchivedHistoryCanBeRead() {
        db.state="DELETED";
        assertThrows(ApiProblem.class,()->materials.version(VERSION));

        db.state="ARCHIVED";
        var archived=materials.version(VERSION);
        assertTrue(Boolean.TRUE.equals(archived.get("archived")));
        assertFalse(archived.containsKey("deleted"));
        db.status="READY";
        db.points.add(Map.of("id","point","pointText","测试知识点","positionNo",1,"origin","MANUAL"));
        var recitations=new Recitations(db,materials,null,null,scope);
        var problem=assertThrows(ApiProblem.class,()->ReflectionTestUtils.invokeMethod(
            recitations,"createDraft","draft",Map.of("versionId",VERSION,"mode","HINT"),""));
        assertEquals(404,problem.status);
    }
    //update-end---author:codex ---date:20261207  for：【F2】拒绝读取已删除材料-----------
    //update-begin---author:codex ---date:20261207  for：【F2】阻止恢复已删除材料-----------
    @Test void deletedMaterialsCannotBeRestoredButArchivedMaterialsCan() {
        db.state="DELETED";
        assertThrows(ApiProblem.class,()->materials.archive("material",Map.of("archived",false)));
        assertEquals(0,db.materialStateUpdates);

        db.state="ARCHIVED";
        materials.archive("material",Map.of("archived",false));
        assertEquals(1,db.materialStateUpdates);
        assertEquals("ACTIVE",db.state);
    }
    //update-end---author:codex ---date:20261207  for：【F2】阻止恢复已删除材料-----------
    @Test void knowledgePointsCannotBeRewrittenAfterRecitation() {
        db.recitations=1;
        db.points.add(Map.of("id","p1","pointText","原知识点","positionNo",1,"origin","MANUAL"));
        var problem=assertThrows(ApiProblem.class,()->materials.replacePoints(VERSION,
            Map.of("items",List.of(Map.of("pointText","改掉旧记录","positionNo",1)))));
        assertEquals(409,problem.status);
        assertEquals("VERSION_IN_USE",problem.code);
        assertEquals("原知识点",db.points.getFirst().get("pointText"));
    }

    @Test void recitationKeepsBoundVersionWhenMaterialGetsANewEdition() {
        db.recitations=1;
        db.boundVersion=VERSION;
        materials.createVersion("material",Map.of(
            "expectedVersionId",VERSION,"title","新版材料","course","未分类",
            "content","新正文","parseMode","MANUAL","points",List.of("新知识点")));
        assertEquals(1,db.versionInserts);
        assertEquals(VERSION,db.boundVersion);
        assertFalse(db.recitationUpdated);
    }

    @Test void recitationCannotSwitchToANewerMaterialVersion() {
        db.findRecitation=new HashMap<>(Map.of("user_id","owner","version_id",VERSION,"mode","HINT","deleted",false));
        db.findRecitation.put("f3_flow",null);
        var recitations=new Recitations(db,materials,null,null,scope);
        var problem=assertThrows(ApiProblem.class,()->ReflectionTestUtils.invokeMethod(
            recitations,"createDraft","draft",
            Map.of("versionId","22222222-2222-4222-8222-222222222222","mode","HINT"),""));
        assertEquals(409,problem.status);
        assertFalse(db.recitationUpdated);
    }

    @Test void autoReextractionDoesNotShortCircuitOnUnchangedBody() {
        db.versionInserts=0;
        materials.createVersion("material",Map.of(
            "expectedVersionId",VERSION,"title","测试材料","course","未分类",
            "content","# 缓存工作原理\n- 数据复用策略","parseMode","AUTO","points",List.of()));
        assertEquals(1,db.versionInserts);
        assertEquals("AUTO",db.mode);
        assertEquals("AWAITING_CONFIRMATION",db.status);
        assertEquals(2,db.points.size());
    }

    private static class MemoryStore extends Store {
        String mode,status;
        String state="ACTIVE";
        String boundVersion;
        Map<String,Object> findRecitation;
        int versionInserts,materialStateUpdates,recitations;
        boolean recitationUpdated;
        final List<Map<String,Object>> points=new ArrayList<>();
        MemoryStore() { super(null,null); }
        @Override public Map<String,Object> row(String sql,Object...args) {
            return Map.ofEntries(
                Map.entry("id","material"),Map.entry("material_id","material"),
                Map.entry("uploader_id","owner"),Map.entry("ownerId","owner"),
                Map.entry("class_id","class"),Map.entry("classId","class"),
                Map.entry("source_type","STUDENT_PERSONAL"),Map.entry("sourceType","STUDENT_PERSONAL"),
                Map.entry("visibility","OWNER_AND_TEACHERS"),
                Map.entry("versionId",VERSION),Map.entry("versionNo",1),
                Map.entry("title","测试材料"),Map.entry("course","未分类"),
                Map.entry("content","# 缓存工作原理\n- 数据复用策略"),Map.entry("state",state),Map.entry("materialState",state),
                Map.entry("archived","ARCHIVED".equals(state)));
        }
        @Override public Optional<Map<String,Object>> find(String sql,Object...args) {
            return sql.contains("FROM recitation") && findRecitation!=null ? Optional.of(findRecitation) : Optional.empty();
        }
        @Override public long count(String sql,Object...args) {
            return sql.contains("FROM recitation") ? recitations : 0;
        }
        @Override public List<Map<String,Object>> list(String sql,Object...args) { return List.copyOf(points); }
        @Override public int run(String sql,Object...args) {
            if(sql.contains("UPDATE recitation") || sql.contains("DELETE FROM recitation")) recitationUpdated=true;
            if(sql.contains("UPDATE material SET state=?")) {materialStateUpdates++;state=(String)args[0];}
            if(sql.contains("INSERT INTO material_version")) {versionInserts++;mode=(String)args[6];status=(String)args[7];}
            if(sql.contains("DELETE FROM knowledge_point")) points.clear();
            if(sql.contains("INSERT INTO knowledge_point")) points.add(Map.of(
                "id",args[0],"pointText",args[2],"positionNo",args[3],"origin",args[4]));
            if(sql.contains("UPDATE material_version SET parse_status")) {
                status=(String)args[0]; if(Boolean.TRUE.equals(args[1])) mode="MANUAL";
            }
            return 1;
        }
    }
}
