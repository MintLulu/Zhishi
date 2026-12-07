package cn.zhishi.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="F3_MYSQL_IT",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes={cn.zhishi.Application.class,F3WorkflowIntegrationTest.TestWorkflow.class},
    properties="app.ai-allow-loopback-http=true")
class F3WorkflowIntegrationTest {
    private static final String CLASS_KEY="fixture-class-f3-key";
    private static final String PERSONAL_KEY="fixture-personal-f3-key";
    private static final String PASSWORD="F3-fixture-integration-Password7!";
    private static final Map<String,Object> CONNECTION=Map.of("protocol","OPENAI_CHAT_COMPLETIONS",
        "endpoint","https://api.openai.com/v1/chat/completions","model","gpt-fixture");
    private final HttpClient http=HttpClient.newHttpClient();
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired WorkflowStub dify;
    @Autowired ClassAiProviderService classAi;
    @MockitoBean ByokTransport provider;
    @LocalServerPort int port;

    @Test
    void selectsExplicitSourcesAndPersistsActualWorkflowResultsWithoutChangingRatings() throws Exception {
        String suffix=UUID.randomUUID().toString();
        String teacherAccount="f3-teacher-"+suffix;
        String learnerAccount="f3-learner-"+suffix;
        String teacher=register(teacherAccount);
        String learner=register(learnerAccount);
        String classroom=UUID.randomUUID().toString();
        db.update("UPDATE app_user SET role='TEACHER' WHERE account_norm=?",teacherAccount);
        db.update("INSERT INTO school_class(id,name,class_code) VALUES(?,?,?)",classroom,"QA F3",suffix);
        db.update("""
            INSERT INTO class_membership(id,class_id,user_id,join_source)
            SELECT UUID(),?,id,'ADMIN' FROM app_user WHERE account_norm=?
            """,classroom,teacherAccount);
        request(learner,"POST","/classes/join",Map.of("joinCode",suffix),200);
        String settings="/admin/classes/"+classroom+"/ai";
        var configuration=new java.util.HashMap<>(CONNECTION);
        configuration.put("apiKey",CLASS_KEY);
        configuration.put("enabled",true);
        request(teacher,"PUT",settings+"/settings",configuration,200);
        assertFalse(request(teacher,"GET",settings+"/student-access",null,200).path("studentApiEnabled").asBoolean());
        assertTrue(request(learner,"GET","/ai/source-preference",null,200).path("eligibleClasses").isEmpty());
        request(teacher,"PUT",settings+"/student-access",Map.of("studentApiEnabled",true),200);
        configuration.remove("enabled");
        configuration.put("apiKey",PERSONAL_KEY);
        request(learner,"PUT","/ai/settings",configuration,200);
        var preference=request(learner,"PUT","/ai/source-preference",Map.of("source","CLASS","classId",classroom),200);
        assertEquals(classroom,preference.at("/eligibleClasses/0/id").asText());
        assertFalse(preference.at("/eligibleClasses/0").has("classConsent"));

        String version=request(learner,"POST","/materials",Map.of("title","F3 Dify fixture",
            "content","Fixture reference","points",List.of("Point A","Point B")),201).path("versionId").asText();
        String point=request(learner,"GET","/material-versions/"+version+"/knowledge-points",null,200)
            .at("/items/0/id").asText();
        var draft=request(learner,"POST","/recitations",Map.of("versionId",version,"mode","HINT",
            "flow","F3_V02","body","Fixture answer."),201);
        String path="/recitations/"+draft.path("id").asText();
        int revision=request(learner,"POST",path+"/evaluate",Map.of("flow","F3_V02","revision",draft.path("revision")),200)
            .path("revision").asInt();
        var sources=request(learner,"GET",path+"/ai-source",null,200);
        assertEquals(classroom,sources.path("classId").asText());
        assertEquals(2,sources.path("options").size());
        assertEquals(0,dify.calls.get());
        var access=Map.of("revision",revision,"source","CLASS","classId",classroom,
            "classConsent",sources.path("classConsent").asText());
        when(provider.completeIfAuthorized(anyString(),any(),anyString(),eq(CLASS_KEY),anyString(),anyString(),anyInt(),any()))
            .thenAnswer(invocation -> {
                assertTrue(invocation.<BooleanSupplier>getArgument(7).getAsBoolean());
                var input=json.readTree(invocation.<String>getArgument(5));
                assertEquals("Fixture reference",input.path("reference").asText());
                return Optional.of(json.writeValueAsString(Map.of("feedback","Overall feedback",
                    "followups",List.of(Map.of("question","How would you apply it?")),
                    "items",List.of(Map.of("knowledgePointId",point,"result","MASTERED",
                        "reason","Explained the point","source","HINT","quote","Fixture answer.")))));
            });
        var pre=request(learner,"POST",path+"/preassessment",access,200);
        assertEquals("Overall feedback",pre.path("feedback").asText());
        assertEquals(point,pre.at("/items/0/knowledgePointId").asText());
        String prompt=pre.at("/followups/0/key").asText();
        request(learner,"PUT",path+"/follow-up/"+prompt,Map.of("answer","My answer"),200);
        assertEquals("My answer",request(learner,"GET",path+"/follow-up",null,200).at("/0/answer").asText());
        var scores=request(learner,"GET",path+"/assessments",null,200);
        assertTrue(scores.path("items").isEmpty());
        assertEquals(revision,scores.path("revision").asInt());

        var personal=new java.util.HashMap<String,Object>(Map.of("revision",revision,"source","PERSONAL",
            "message","为什么第一个是掌握？","targetKnowledgePointId",point,"selections",List.of()));
        when(provider.complete(anyString(),any(),anyString(),eq(PERSONAL_KEY),anyString(),anyString(),anyInt()))
            .thenReturn(Optional.of(json.writeValueAsString(Map.of("kind","EXPLAIN","knowledgePointId",point,"message","Reason"))),
                Optional.empty());
        assertEquals("Reason",request(learner,"POST",path+"/assessment-chat",personal,200).path("message").asText());
        assertFalse(request(learner,"POST",path+"/assessment-chat",personal,200).path("available").asBoolean());
        var result=request(learner,"GET",path,null,200).path("aiResult");
        assertEquals("Overall feedback",result.at("/preassessment/feedback").asText());
        assertEquals("为什么第一个是掌握？",result.at("/chats/0/question").asText());
        assertEquals(1,result.path("chats").size());

        request(teacher,"PUT",settings+"/student-access",Map.of("studentApiEnabled",false),200);
        int before=dify.calls.get();
        assertTrue(request(learner,"POST",path+"/preassessment",access,200).path("refreshAiSource").asBoolean());
        assertEquals(before,dify.calls.get());
        verify(provider,times(1)).completeIfAuthorized(anyString(),any(),anyString(),eq(CLASS_KEY),anyString(),anyString(),anyInt(),any());

        request(teacher,"PUT",settings+"/student-access",Map.of("studentApiEnabled",true),200);
        var fresh=request(learner,"GET",path+"/ai-source",null,200).path("classConsent").asText();
        assertFalse(fresh.isBlank());
        db.update("""
            UPDATE class_membership SET state='REMOVED' WHERE class_id=?
              AND user_id=(SELECT id FROM app_user WHERE account_norm=?)
            """,classroom,teacherAccount);
        assertTrue(request(learner,"POST",path+"/preassessment",Map.of("revision",revision,
            "source","CLASS","classId",classroom,"classConsent",fresh),200).path("refreshAiSource").asBoolean());
        assertEquals(before,dify.calls.get());
        var revoked=request(learner,"GET","/ai/source-preference",null,200);
        assertEquals(classroom,revoked.path("classId").asText());
        assertTrue(revoked.path("eligibleClasses").isEmpty());
        db.update("""
            UPDATE class_membership SET state='ACTIVE' WHERE class_id=?
              AND user_id=(SELECT id FROM app_user WHERE account_norm=?)
            """,classroom,teacherAccount);
        var expired=request(teacher,"GET",settings+"/settings",null,200);
        assertTrue(expired.path("reconfigurationRequired").asBoolean());
        assertFalse(expired.path("enabled").asBoolean());
        assertFalse(expired.path("canRetainKey").asBoolean());
        assertTrue(request(learner,"GET","/ai/source-preference",null,200).path("eligibleClasses").isEmpty());
        var savedAgain=new java.util.HashMap<>(CONNECTION);
        savedAgain.put("apiKey",CLASS_KEY);
        savedAgain.put("enabled",true);
        request(teacher,"PUT",settings+"/settings",savedAgain,200);
        assertTrue(request(learner,"POST",path+"/preassessment",Map.of("revision",revision,
            "source","CLASS","classId",classroom,"classConsent",fresh),200).path("refreshAiSource").asBoolean());
        db.update("UPDATE app_user SET status='DISABLED' WHERE account_norm=?",teacherAccount);
        db.update("UPDATE app_user SET status='ACTIVE' WHERE account_norm=?",teacherAccount);
        assertFalse(request(teacher,"GET",settings+"/settings",null,200).path("enabled").asBoolean());
        assertTrue(request(learner,"GET","/ai/source-preference",null,200).path("eligibleClasses").isEmpty());
        assertEquals(before,dify.calls.get());
    }

    @Test
    void bindsAdministratorKeysToTheirClassAssignment() throws Exception {
        String suffix=UUID.randomUUID().toString();
        String adminAccount="f3-admin-"+suffix;
        String admin=register(adminAccount);
        String learner=register("f3-admin-learner-"+suffix);
        String classroom=UUID.randomUUID().toString();
        db.update("INSERT INTO school_class(id,name,class_code) VALUES(?,?,?)",classroom,"F3 assigned class",suffix);
        db.update("UPDATE app_user SET role='ADMIN' WHERE account_norm=?",adminAccount);
        String adminId=db.queryForObject("SELECT id FROM app_user WHERE account_norm=?",String.class,adminAccount);
        request(learner,"POST","/classes/join",Map.of("joinCode",suffix),200);
        String path="/admin/classes/"+classroom+"/ai";
        var configuration=new java.util.HashMap<>(CONNECTION);
        configuration.put("apiKey",CLASS_KEY);
        configuration.put("enabled",true);
        request(admin,"GET",path+"/settings",null,403);
        request(admin,"PUT",path+"/settings",configuration,403);
        request(admin,"PUT",path+"/student-access",Map.of("studentApiEnabled",true),403);

        db.update("INSERT INTO admin_class(admin_id,class_id) VALUES(?,?)",adminId,classroom);
        request(admin,"PUT",path+"/student-access",Map.of("studentApiEnabled",true),200);
        assertTrue(request(admin,"PUT",path+"/settings",configuration,200).path("canRetainKey").asBoolean());
        assertEquals(classroom,request(learner,"GET","/ai/source-preference",null,200).at("/eligibleClasses/0/id").asText());
        db.update("DELETE FROM admin_class WHERE admin_id=? AND class_id=?",adminId,classroom);
        assertTrue(request(learner,"GET","/ai/source-preference",null,200).path("eligibleClasses").isEmpty());
        request(admin,"DELETE",path+"/settings",null,403);
        db.update("INSERT INTO admin_class(admin_id,class_id) VALUES(?,?)",adminId,classroom);
        assertTrue(request(admin,"GET",path+"/settings",null,200).path("reconfigurationRequired").asBoolean());
        assertTrue(request(learner,"GET","/ai/source-preference",null,200).path("eligibleClasses").isEmpty());
        var retain=new java.util.HashMap<>(configuration);
        retain.remove("apiKey");
        request(admin,"PUT",path+"/settings",retain,400);
        request(admin,"PUT",path+"/settings",configuration,200);

        var supers=db.queryForList("SELECT id FROM app_user WHERE role='SUPER_ADMIN'",String.class);
        String superId;
        if (supers.isEmpty()) {
            String superAccount="f3-super-"+suffix;
            register(superAccount);
            db.update("UPDATE app_user SET role='SUPER_ADMIN',display_name='超级管理员' WHERE account_norm=?",superAccount);
            superId=db.queryForObject("SELECT id FROM app_user WHERE account_norm=?",String.class,superAccount);
        } else {
            superId=supers.getFirst();
        }
        try {
            assertEquals(true,classAi.save(superId,classroom,configuration,true).get("usable"));
            db.update("DELETE FROM admin_class WHERE admin_id=? AND class_id=?",adminId,classroom);
            assertEquals(classroom,request(learner,"GET","/ai/source-preference",null,200).at("/eligibleClasses/0/id").asText());
        } finally {
            classAi.delete(superId,classroom,true);
            if (supers.isEmpty()) db.update("UPDATE app_user SET role='STUDENT' WHERE id=?",superId);
        }
    }

    @Test
    void includesLinkedClassVersionInStatisticsAndRedactsHistoryAfterMembershipEnds() throws Exception {
        String suffix=UUID.randomUUID().toString();
        String teacherAccount="f3-stat-teacher-"+suffix;
        String learnerAccount="f3-stat-learner-"+suffix;
        String teacher=register(teacherAccount);
        String learner=register(learnerAccount);
        String classroom=UUID.randomUUID().toString();
        db.update("UPDATE app_user SET role='TEACHER' WHERE account_norm=?",teacherAccount);
        db.update("INSERT INTO school_class(id,name,class_code) VALUES(?,?,?)",classroom,"F3 Statistics",suffix);
        db.update("""
            INSERT INTO class_membership(id,class_id,user_id,join_source)
            SELECT UUID(),?,id,'ADMIN' FROM app_user WHERE account_norm=?
            """,classroom,teacherAccount);
        request(learner,"POST","/classes/join",Map.of("joinCode",suffix),200);
        var original=request(teacher,"POST","/admin/materials",Map.of("classId",classroom,
            "title","Original version","content","Restricted classroom reference","points",List.of("Point only for class")),201);
        String version=original.path("versionId").asText();
        String course=request(learner,"POST","/library/courses",Map.of("title","F3 private shelf","description",""),200)
            .path("id").asText();
        String chapter=request(learner,"POST","/library/courses/"+course+"/chapters",Map.of("title","Chapter"),200)
            .path("id").asText();
        request(learner,"PUT","/library/chapters/"+chapter+"/materials/"+original.path("id").asText(),null,200);
        assertEquals(original.path("id"),request(learner,"GET","/library/courses/"+course,null,200)
            .at("/chapters/0/materials/0/id"));

        String point=request(learner,"GET","/material-versions/"+version+"/knowledge-points",null,200)
            .at("/items/0/id").asText();
        finish(learner,version,point,"MISSED");
        String history=finish(learner,version,point,"MASTERED");
        var progress=request(teacher,"GET","/admin/classes/"+classroom+"/knowledge-point-progress?versionId="+version,null,200)
            .at("/items/0");
        assertEquals(1,progress.path("mastered").asInt());
        assertEquals(0,progress.path("missed").asInt());
        assertFalse(progress.has("body"));
        request(teacher,"GET",history,null,403);
        assertEquals(classroom,request(learner,"GET",history+"/share-targets",null,200).at("/0/id").asText());
        db.update("""
            UPDATE class_membership SET state='REMOVED' WHERE class_id=?
              AND user_id=(SELECT id FROM app_user WHERE account_norm=?)
            """,classroom,learnerAccount);
        request(learner,"GET","/material-versions/"+version,null,404);
        var saved=request(learner,"GET",history+"/export",null,200);
        assertFalse(saved.path("materialAccessible").asBoolean());
        assertFalse(saved.has("content"));
        assertFalse(saved.has("points"));
        assertEquals("My own practice.",saved.path("body").asText());
        assertEquals("MASTERED",saved.at("/assessmentItems/0/result").asText());
        assertTrue(request(learner,"GET",history+"/share-targets",null,200).isEmpty());
    }

    private String finish(String learner,String version,String point,String rating) throws Exception {
        var created=request(learner,"POST","/recitations",Map.of("versionId",version,
            "mode","HINT","flow","F3_V02","body","My own practice."),201);
        String path="/recitations/"+created.path("id").asText();
        var assessed=request(learner,"POST",path+"/evaluate",Map.of("flow","F3_V02","revision",created.path("revision")),200);
        var saved=request(learner,"PUT",path+"/assessments",Map.of("revision",assessed.path("revision"),
            "items",List.of(Map.of("knowledgePointId",point,"result",rating))),200);
        request(learner,"POST",path+"/complete",Map.of("revision",saved.path("revision")),200);
        return path;
    }

    private String register(String account) throws Exception {
        return request(null,"POST","/auth/register",Map.of("account",account,"displayName","F3 fixture",
            "password",PASSWORD),201).path("accessToken").asText();
    }

    private JsonNode request(String token,String method,String path,Map<String,?> payload,int status) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path))
            .timeout(Duration.ofSeconds(15));
        if (token!=null) request.header("Authorization","Bearer "+token);
        if (payload!=null) request.header("Content-Type","application/json");
        request.method(method,payload==null?HttpRequest.BodyPublishers.noBody():
            HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        var reply=http.send(request.build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(status,reply.statusCode(),method+" "+path+" "+reply.body());
        return json.readTree(reply.body()).path("data");
    }

    @TestConfiguration(proxyBeanMethods=false)
    static class TestWorkflow {
        @Bean(destroyMethod="close")
        WorkflowStub workflowStub(ObjectMapper json) throws IOException {
            return new WorkflowStub(json);
        }

        @Bean @Primary
        DifyWorkflow controlledWorkflow(ObjectMapper json,AiProviderService personal,ClassAiProviderService classrooms,
                                        WorkflowStub dify) {
            return new DifyWorkflow(json,personal,classrooms,"fixture-workflow",dify.url(),Duration.ofSeconds(5));
        }
    }

    static final class WorkflowStub implements AutoCloseable {
        private final HttpServer server;
        private final ObjectMapper json;
        private final AtomicInteger calls=new AtomicInteger();

        WorkflowStub(ObjectMapper json) throws IOException {
            this.json=json;
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/workflows/run",this::reply);
            server.start();
        }

        URI url() { return URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/workflows/run"); }

        private void reply(HttpExchange exchange) throws IOException {
            try (exchange) {
                calls.incrementAndGet();
                var input=json.readTree(exchange.getRequestBody()).path("inputs");
                String stage=input.path("stage").asText();
                var output=json.createObjectNode().put("stage",stage).put("operation",input.path("operation").asText())
                    .put("correlationId",input.path("correlation_id").asText());
                if ("PREPARE".equals(stage)) {
                    output.put("system","Fixture assessment prompt").put("user",input.path("request_json").asText()).put("maxTokens",300);
                } else {
                    output.set("value",json.readTree(input.path("model_text").asText()));
                }
                byte[] body=json.writeValueAsBytes(Map.of("data",Map.of("status","succeeded",
                    "outputs",Map.of("result",json.writeValueAsString(output)))));
                exchange.sendResponseHeaders(200,body.length);
                exchange.getResponseBody().write(body);
            }
        }

        @Override public void close() { server.stop(0); }
    }
}
