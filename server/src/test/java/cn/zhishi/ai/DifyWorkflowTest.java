package cn.zhishi.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DifyWorkflowTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void invokesPublishedWorkflowWithTheSingleJsonStringInput() throws Exception {
        var call = new AtomicReference<String>();
        var authorization = new AtomicReference<String>();
        var workflow = fakeWorkflow(response("succeeded", "{\"items\":[]}"),
            call, authorization, new AtomicInteger());
        try {
            var request = Map.of("operation", "PREASSESS", "hintBody", "学生输入", "mode", "HINT");
            assertEquals(0, workflow.client().run("anon-for-test", request).orElseThrow().get("items").size());
            assertEquals("Bearer offline-test-key", authorization.get());
            var sent = json.readTree(call.get());
            assertEquals("blocking", sent.path("response_mode").asText());
            assertEquals("anon-for-test", sent.path("user").asText());
            assertTrue(sent.at("/inputs/request_json").isTextual());
            assertEquals(json.valueToTree(request), json.readTree(sent.at("/inputs/request_json").asText()));
            assertEquals(1, sent.path("inputs").size());
        } finally {
            workflow.server().stop(0);
        }
    }

    @Test
    void rejectsFailedRunInvalidResultAndLongInput() throws Exception {
        var calls = new AtomicInteger();
        for (String response : new String[] {
            response("failed", "{\"items\":[]}"),
            response("succeeded", "not JSON"),
            response("succeeded", "{\"items\":[],\"items\":[]}"),
            response("succeeded", Map.of("items", java.util.List.of()))
        }) {
            var workflow = fakeWorkflow(response, new AtomicReference<>(), new AtomicReference<>(), calls);
            try {
                assertTrue(workflow.client().run("anon", Map.of("operation", "PREASSESS")).isEmpty());
                assertTrue(workflow.client().run("anon", Map.of("reference", "长".repeat(96_001))).isEmpty());
            } finally {
                workflow.server().stop(0);
            }
        }
        assertEquals(4, calls.get());
        assertFalse(new DifyWorkflow(json, "https://api.dify.ai/v1/workflows/run", "").configured());
    }

    private String response(String status, Object result) throws Exception {
        return json.writeValueAsString(Map.of("data", Map.of(
            "status", status, "outputs", Map.of("result", result))));
    }

    private FakeWorkflow fakeWorkflow(String response, AtomicReference<String> call,
                                      AtomicReference<String> authorization, AtomicInteger calls) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/workflows/run", exchange -> {
            calls.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            call.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            var body = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        var client = new DifyWorkflow(json, "http://127.0.0.1:" + server.getAddress().getPort()
            + "/v1/workflows/run", "offline-test-key");
        return new FakeWorkflow(server, client);
    }

    private record FakeWorkflow(HttpServer server, DifyWorkflow client) {}
}
