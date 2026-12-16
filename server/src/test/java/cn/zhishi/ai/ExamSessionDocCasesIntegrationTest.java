package cn.zhishi.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F3 迭代三测试文档（模块 19）里依赖 AI 的用例：评估失败后重试、AI 评估后改判并确认、评估期间会话被修改。
 * 与 {@link ExamSessionWorkflowIntegrationTest} 共用本地 Dify 桩，模型输出由 mock 的 ByokTransport 按模式给出。
 */
@EnabledIfEnvironmentVariable(named = "F3_MYSQL_IT", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = {cn.zhishi.Application.class, ExamSessionWorkflowIntegrationTest.TestWorkflow.class},
    properties = {"app.ai-allow-loopback-http=true", "app.ai-attempts-per-minute=100"})
class ExamSessionDocCasesIntegrationTest {
    private static final String PASSWORD = "F3-exam-doc-cases-Password7!";
    private static final String POINT_A = "TCP 通过三次握手建立可靠连接";
    private static final String POINT_B = "UDP 是无连接的传输层协议";
    private final HttpClient http = HttpClient.newHttpClient();
    private final AtomicReference<String> mode = new AtomicReference<>("OK");
    private final AtomicReference<Runnable> duringEvaluation = new AtomicReference<>(() -> {});
    @Autowired ObjectMapper json;
    @MockitoBean ByokTransport provider;
    @LocalServerPort int port;

    @Test
    void failedEvaluationCanBeRetriedThenRevisedAndConfirmed() throws Exception {
        String learner = learner();
        String path = endedSession(learner);

        mode.set("FAIL");
        var failed = request(learner, "POST", path + "/evaluate", Map.of(), 200);
        assertEquals("FAILED", failed.path("state").asText(), "模型无输出时评估失败");
        assertTrue(failed.path("notice").asText().contains("可重试"));
        assertTrue(failed.path("points").get(0).path("aiResult").isNull());

        mode.set("OK");
        var retried = request(learner, "POST", path + "/evaluate", Map.of(), 200);
        assertEquals("EVALUATING", retried.path("state").asText(), "重试成功后进入待确认");
        assertTrue(retried.path("notice").isMissingNode() || retried.path("notice").isNull());
        assertEquals(List.of("MASTERED", "MASTERED"), results(retried, "aiResult"));

        var revised = request(learner, "PUT", path + "/assessment", Map.of("revision", retried.path("revision").asInt(),
            "items", List.of(Map.of("seq", 2, "result", "UNSURE"))), 200);
        assertEquals("UNSURE", revised.at("/points/1/finalResult").asText(), "学生改判后保存为草稿");
        var done = request(learner, "POST", path + "/confirm", Map.of("revision", revised.path("revision").asInt(),
            "items", List.of(Map.of("seq", 1, "result", "MASTERED"), Map.of("seq", 2, "result", "UNSURE"))), 200);
        assertEquals("COMPLETED", done.path("state").asText());
        assertEquals(List.of("MASTERED", "UNSURE"), results(done, "finalResult"));
        assertEquals(List.of("MASTERED", "MASTERED"), results(done, "aiResult"), "确认后保留 AI 原建议");
    }

    @Test
    void evaluationRejectsResultsWhenTheSessionChangedMeanwhile() throws Exception {
        String learner = learner();
        String path = endedSession(learner);
        mode.set("FAIL");
        request(learner, "POST", path + "/evaluate", Map.of(), 200);

        mode.set("OK");
        duringEvaluation.set(() -> {
            try {
                int revision = request(learner, "GET", path, null, 200).path("revision").asInt();
                request(learner, "PUT", path + "/assessment", Map.of("revision", revision,
                    "items", List.of(Map.of("seq", 1, "result", "UNSURE"))), 200);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        var conflict = rawRequest(learner, "POST", path + "/evaluate", Map.of());
        assertEquals(409, conflict.statusCode(), conflict.body());
        assertTrue(conflict.body().contains("会话已在别处更新，请刷新后重试"));
        duringEvaluation.set(() -> {});
        var current = request(learner, "GET", path, null, 200);
        assertEquals("FAILED", current.path("state").asText(), "旧的评估结果没有写入");
        assertEquals("UNSURE", current.at("/points/0/finalResult").asText(), "另一处的修改保留");
        assertTrue(current.at("/points/0/aiResult").isNull());
    }

    @Test
    void staleTabAnswerIsRejectedInsteadOfLandingOnTheNextPoint() throws Exception {
        String learner = learner();
        String path = startedSession(learner);
        request(learner, "POST", path + "/turns", Map.of("requestId", UUID.randomUUID().toString(),
            "action", "ANSWER", "content", "三次握手：SYN、SYN+ACK、ACK", "seq", 1), 200);
        var stale = rawRequest(learner, "POST", path + "/turns", Map.of("requestId", UUID.randomUUID().toString(),
            "action", "ANSWER", "content", "另一页对第 1 题的回答", "seq", 1));
        assertEquals(409, stale.statusCode(), stale.body());
        assertTrue(stale.body().contains("会话已在别处更新，请刷新后继续"));
        var current = request(learner, "GET", path, null, 200);
        assertEquals(2, current.path("currentSeq").asInt(), "旧页面的回答没有落到第 2 题");
        assertEquals("ASKED", current.at("/points/1/state").asText());
    }

    private String learner() throws Exception {
        String account = "f3-doc-" + UUID.randomUUID().toString().substring(0, 12);
        request(null, "POST", "/auth/register", Map.of("account", account, "displayName", account, "password", PASSWORD), 201);
        String token = request(null, "POST", "/auth/login", Map.of("account", account, "password", PASSWORD), 200)
            .path("accessToken").asText();
        request(token, "PUT", "/ai/settings", Map.of("protocol", "OPENAI_CHAT_COMPLETIONS",
            "endpoint", "https://api.openai.com/v1/chat/completions", "model", "gpt-fixture", "apiKey", "fixture-doc-key"), 200);
        when(provider.complete(anyString(), any(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenAnswer(call -> reply(json.readTree((String) call.getArgument(5))));
        return token;
    }

    /** 建课程并开始备考，返回会话路径。 */
    private String startedSession(String learner) throws Exception {
        var material = request(learner, "POST", "/materials", Map.of("title", "传输层",
            "content", "讲义：" + POINT_A + "。" + POINT_B + "。", "points", List.of(POINT_A, POINT_B)), 201);
        String materialId = material.hasNonNull("id") ? material.path("id").asText() : material.path("materialId").asText();
        String course = request(learner, "POST", "/library/courses", Map.of("title", "计算机网络"), 200).path("id").asText();
        String chapter = request(learner, "POST", "/library/courses/" + course + "/chapters", Map.of("title", "传输层"), 200)
            .path("id").asText();
        request(learner, "PUT", "/library/chapters/" + chapter + "/materials/" + materialId, null, 200);
        var session = request(learner, "POST", "/exam-sessions", Map.of("courseId", course,
            "requestId", UUID.randomUUID().toString()), 200);
        String path = "/exam-sessions/" + session.path("id").asText();
        return path;
    }

    /** 开始备考并答完两题，返回会话路径。 */
    private String endedSession(String learner) throws Exception {
        String path = startedSession(learner);
        request(learner, "POST", path + "/turns", Map.of("requestId", UUID.randomUUID().toString(),
            "action", "ANSWER", "content", "三次握手：SYN、SYN+ACK、ACK"), 200);
        var last = request(learner, "POST", path + "/turns", Map.of("requestId", UUID.randomUUID().toString(),
            "action", "ANSWER", "content", "UDP 不用建立连接"), 200);
        assertEquals("ENDED", last.at("/session/state").asText());
        return path;
    }

    /** 出题时正常提问；评估时按模式：FAIL 无输出，OK 每题以本题作答为证据判为掌握。 */
    private Optional<String> reply(JsonNode request) throws Exception {
        if (request.has("task")) return Optional.of(json.writeValueAsString(Map.of("message", "AI 提问：请用自己的话解释这一点。")));
        if ("FAIL".equals(mode.get())) return Optional.empty();
        duringEvaluation.get().run();
        var items = json.createArrayNode();
        for (var item : request.path("items")) {
            int studentTurn = -1;
            for (var turn : item.path("turns")) if ("STUDENT".equals(turn.path("role").asText())) studentTurn = turn.path("seq").asInt();
            ObjectNode out = items.addObject().put("seq", item.path("seq").asInt()).put("result", "MASTERED")
                .put("confidence", "HIGH").put("reason", "回答覆盖了关键步骤");
            out.putArray("evidence").add(studentTurn);
        }
        return Optional.of(json.writeValueAsString(Map.of("items", items)));
    }

    private static List<String> results(JsonNode session, String field) {
        var list = new ArrayList<String>();
        session.path("points").forEach(point -> list.add(point.path(field).asText()));
        return list;
    }

    private HttpResponse<String> rawRequest(String token, String method, String path, Map<String, ?> payload) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
            .timeout(Duration.ofSeconds(15));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (payload != null) builder.header("Content-Type", "application/json");
        builder.method(method, payload == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode request(String token, String method, String path, Map<String, ?> payload, int status) throws Exception {
        var reply = rawRequest(token, method, path, payload);
        assertEquals(status, reply.statusCode(), method + " " + path + " " + reply.body());
        var body = json.readTree(reply.body());
        return body.has("data") ? body.path("data") : body;
    }
}
