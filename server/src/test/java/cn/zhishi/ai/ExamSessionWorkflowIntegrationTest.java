package cn.zhishi.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F3 迭代三：课程备考对话与 AI 掌握评估走真实的 Dify 两阶段协议（本地桩）和个人 BYOK 来源。
 * 模型输出由 mock 的 ByokTransport 给出，用来覆盖：AI 出题、泄露知识点时回退模板、评估证据校验与部分失败。
 */
@EnabledIfEnvironmentVariable(named = "F3_MYSQL_IT", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = {cn.zhishi.Application.class, ExamSessionWorkflowIntegrationTest.TestWorkflow.class},
    properties = {"app.ai-allow-loopback-http=true", "app.ai-attempts-per-minute=100"})
class ExamSessionWorkflowIntegrationTest {
    private static final String PASSWORD = "F3-exam-integration-Password7!";
    private static final String POINT_A = "TCP 通过三次握手建立可靠连接";
    private static final String POINT_B = "UDP 是无连接的传输层协议";
    private final HttpClient http = HttpClient.newHttpClient();
    @Autowired ObjectMapper json;
    @MockitoBean ByokTransport provider;
    @LocalServerPort int port;

    @Test
    void aiTutorAndAssessmentUseTheWorkflowAndRejectUnsupportedOutput() throws Exception {
        String learner = register("f3-exam-" + UUID.randomUUID().toString().substring(0, 12));
        var connection = new HashMap<String, Object>(Map.of("protocol", "OPENAI_CHAT_COMPLETIONS",
            "endpoint", "https://api.openai.com/v1/chat/completions", "model", "gpt-fixture", "apiKey", "fixture-exam-key"));
        request(learner, "PUT", "/ai/settings", connection, 200);
        when(provider.complete(anyString(), any(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenAnswer(call -> Optional.of(modelReply(json.readTree((String) call.getArgument(5)))));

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
        var first = request(learner, "GET", path + "/messages", null, 200).path("items").get(0);
        assertTrue(first.path("ai").asBoolean(), "配置了个人 AI 时由模型出题");
        assertEquals("AI 提问：请解释连接是怎样建立的？", first.path("content").asText());

        var answered = request(learner, "POST", path + "/turns", Map.of("requestId", UUID.randomUUID().toString(),
            "action", "ANSWER", "content", "三次握手：SYN、SYN+ACK、ACK"), 200);
        int answerA = answered.at("/messages/0/seq").asInt();
        var second = answered.path("messages").get(1);
        assertEquals("QUESTION", second.path("kind").asText());
        assertFalse(second.path("ai").asBoolean(), "模型原样泄露知识点时改用模板题");
        assertFalse(second.path("content").asText().contains(POINT_B));

        var last = request(learner, "POST", path + "/turns", Map.of("requestId", UUID.randomUUID().toString(),
            "action", "ANSWER", "content", "UDP 不用建立连接"), 200);
        assertEquals("ENDED", last.at("/session/state").asText());

        var evaluated = request(learner, "POST", path + "/evaluate", Map.of(), 200);
        var a = evaluated.path("points").get(0);
        assertEquals("MASTERED", a.path("aiResult").asText());
        assertEquals("HIGH", a.path("aiConfidence").asText());
        assertEquals(List.of(answerA), json.convertValue(a.path("aiEvidence"), List.class));
        assertTrue(evaluated.path("points").get(1).path("aiResult").isNull(), "引用别题对话作为证据的建议被丢弃");
        assertEquals("FAILED", evaluated.path("state").asText());
        assertTrue(evaluated.path("notice").asText().contains("手动评定"));

        var done = request(learner, "POST", path + "/confirm", Map.of("revision", evaluated.path("revision").asInt(),
            "items", List.of(Map.of("seq", 1, "result", "MASTERED"), Map.of("seq", 2, "result", "UNSURE"))), 200);
        assertEquals("COMPLETED", done.path("state").asText());
        assertEquals("MASTERED", done.at("/points/0/aiResult").asText(), "确认后保留 AI 建议，便于对比");
    }

    /** 模拟模型：出题时第二题故意泄露原文；评估时第一题给出合规证据，第二题引用第一题的对话。 */
    private String modelReply(JsonNode request) throws Exception {
        if (request.has("task")) {
            String point = request.at("/point/pointText").asText();
            String message = POINT_B.equals(point) ? "请回答：" + POINT_B : "AI 提问：请解释连接是怎样建立的？";
            return json.writeValueAsString(Map.of("message", message));
        }
        var items = json.createArrayNode();
        int answerOfFirst = -1;
        for (var item : request.path("items")) {
            int seq = item.path("seq").asInt();
            int studentTurn = -1;
            for (var turn : item.path("turns")) if ("STUDENT".equals(turn.path("role").asText())) studentTurn = turn.path("seq").asInt();
            if (answerOfFirst < 0) answerOfFirst = studentTurn;
            ObjectNode out = items.addObject().put("seq", seq).put("result", "MASTERED").put("confidence", "HIGH")
                .put("reason", "回答覆盖了关键步骤");
            out.putArray("evidence").add(seq == 1 ? studentTurn : answerOfFirst);
        }
        return json.writeValueAsString(Map.of("items", items));
    }

    private String register(String account) throws Exception {
        request(null, "POST", "/auth/register", Map.of("account", account, "displayName", account, "password", PASSWORD), 201);
        return request(null, "POST", "/auth/login", Map.of("account", account, "password", PASSWORD), 200)
            .path("accessToken").asText();
    }

    private JsonNode request(String token, String method, String path, Map<String, ?> payload, int status) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
            .timeout(Duration.ofSeconds(15));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (payload != null) builder.header("Content-Type", "application/json");
        builder.method(method, payload == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        var reply = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, reply.statusCode(), method + " " + path + " " + reply.body());
        var body = json.readTree(reply.body());
        return body.has("data") ? body.path("data") : body;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestWorkflow {
        @Bean(destroyMethod = "close")
        WorkflowEcho workflowEcho(ObjectMapper json) throws IOException {
            return new WorkflowEcho(json);
        }

        @Bean @Primary
        DifyWorkflow controlledWorkflow(ObjectMapper json, AiProviderService personal, ClassAiProviderService classrooms,
                                        WorkflowEcho dify) {
            return new DifyWorkflow(json, personal, classrooms, "fixture-workflow", dify.url(), Duration.ofSeconds(5));
        }
    }

    /** 本地 Dify 桩：PREPARE 把请求原样作为 user 提示返回，FINALIZE 把模型文本解析为 value。 */
    static final class WorkflowEcho implements AutoCloseable {
        private final HttpServer server;
        private final ObjectMapper json;

        WorkflowEcho(ObjectMapper json) throws IOException {
            this.json = json;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/workflows/run", this::reply);
            server.start();
        }

        URI url() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/workflows/run"); }

        private void reply(HttpExchange exchange) throws IOException {
            try (exchange) {
                var input = json.readTree(exchange.getRequestBody()).path("inputs");
                String stage = input.path("stage").asText();
                var output = json.createObjectNode().put("stage", stage).put("operation", input.path("operation").asText())
                    .put("correlationId", input.path("correlation_id").asText());
                if ("PREPARE".equals(stage)) {
                    output.put("system", "Fixture exam prompt").put("user", input.path("request_json").asText()).put("maxTokens", 600);
                } else {
                    output.set("value", json.readTree(input.path("model_text").asText()));
                }
                byte[] body = json.writeValueAsBytes(Map.of("data", Map.of("status", "succeeded",
                    "outputs", Map.of("result", json.writeValueAsString(output)))));
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        }

        @Override public void close() { server.stop(0); }
    }
}
