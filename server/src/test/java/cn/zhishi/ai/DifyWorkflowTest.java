package cn.zhishi.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.mockito.MockMakers;
import static cn.zhishi.ai.DifyWorkflow.Operation.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DifyWorkflowTest {
    private static final String OWNER = "offline-owner-id";
    private static final String GENERATION = "offline-generation";
    private static final String PROVIDER_KEY = "personal-upstream-test-secret";
    private static final String WORKFLOW_KEY = "offline-workflow-app-key";
    private static final Map<String, Object> REQUEST = Map.of("hintBody", "学生输入", "mode", "HINT");
    private static final String ADVICE = "{\"kind\":\"EXPLAIN\",\"message\":\"说明\"}";
    private final ObjectMapper json = new ObjectMapper();
    private final List<String> events = new CopyOnWriteArrayList<>();
    private final List<JsonNode> received = new CopyOnWriteArrayList<>();
    private final List<String> headers = new CopyOnWriteArrayList<>();
    private final AtomicBoolean changed = new AtomicBoolean();
    private final ClassAiProviderService classes = mock(ClassAiProviderService.class,
        withSettings().mockMaker(MockMakers.SUBCLASS));
    private final AiProviderService providers = mock(AiProviderService.class,
        withSettings().mockMaker(MockMakers.SUBCLASS));

    @Test
    void runsAllThreeWorkflowsAroundOneCurrentOwnerRequestEach() throws Exception {
        for (var operation : DifyWorkflow.Operation.values()) {
            events.clear();
            received.clear();
            headers.clear();
            String model = switch (operation) {
                case PREASSESS -> "{\"items\":[]}";
                case CHAT -> ADVICE;
                case SUGGEST -> "建议原文";
            };
            JsonNode expected = operation == SUGGEST
                ? json.valueToTree(Map.of("suggestion", model))
                : json.readTree(model);
            installProvider(OWNER, model);
            try (var fixture = fixture(this::echo, Duration.ofSeconds(8))) {
                var actual = fixture.client().run(OWNER, operation, REQUEST).orElseThrow();
                assertEquals(expected, actual);
            }
            assertEquals(List.of("PREPARE", "PROVIDER", "FINALIZE"), events);
            assertEquals(List.of("Bearer " + WORKFLOW_KEY, "Bearer " + WORKFLOW_KEY), headers);
            assertEquals(received.get(0).path("user"), received.get(1).path("user"));
            assertNotEquals(OWNER, received.get(0).path("user").asText());
            var prepare = received.get(0).path("inputs");
            var finish = received.get(1).path("inputs");
            assertEquals(5, prepare.size());
            assertEquals(prepare.path("correlation_id"), finish.path("correlation_id"));
            assertEquals(prepare.path("request_json"), finish.path("request_json"));
            assertEquals(json.valueToTree(REQUEST), json.readTree(prepare.path("request_json").asText()));
            assertEquals("", prepare.path("model_text").asText());
            assertEquals(model, finish.path("model_text").asText());
            assertEquals(operation.name(), prepare.path("operation").asText());
            assertFalse(received.toString().contains(PROVIDER_KEY));
        }
    }

    @Test
    void boundsTheProviderBudgetByPreassessmentPointCountWithoutRetry() throws Exception {
        installProvider(OWNER, "{\"items\":[]}");
        var request = Map.of("mode", "HINT", "points", List.of(Map.of("knowledgePointId", "one", "pointText", "缓存")));
        try (var fixture = fixture(input -> {
            var result = echo(input);
            if ("PREPARE".equals(input.path("stage").asText())) result.put("maxTokens", 16_384);
            return result;
        }, Duration.ofSeconds(8))) {
            assertTrue(fixture.client().run(OWNER, PREASSESS, request).isPresent());
        }
        verify(providers).complete(eq(OWNER), eq(GENERATION + OWNER), anyString(), anyString(), eq(672));
        assertEquals(List.of("PREPARE", "PROVIDER", "FINALIZE"), events);
    }

    @Test
    void rejectsUnsupportedPrepareFieldsCorrelationAndOversizedInputsBeforeProvider() throws Exception {
        installProvider(OWNER, ADVICE);
        for (UnaryOperator<ObjectNode> mutate : List.<UnaryOperator<ObjectNode>>of(
            result -> result.put("operation", "SUGGEST"),
            result -> result.put("stage", "FINALIZE"),
            result -> result.put("correlationId", "other"),
            result -> result.put("model", "ignored"),
            result -> result.put("maxTokens", 769),
            result -> result.put("user", "modified")
        )) {
            try (var fixture = fixture(input -> mutate.apply(echo(input)), Duration.ofSeconds(8))) {
                assertTrue(fixture.client().run(OWNER, CHAT, REQUEST).isEmpty());
            }
        }
        try (var fixture = fixture(this::echo, Duration.ofSeconds(8))) {
            int calls = received.size();
            assertTrue(fixture.client().run(OWNER, CHAT, Map.of("reference", "长".repeat(96_001))).isEmpty());
            assertTrue(fixture.client().run(OWNER, CHAT, Map.of("operation", "CHAT")).isEmpty());
            assertTrue(fixture.client().run(OWNER, CHAT, Map.of("reference", PROVIDER_KEY)).isEmpty());
            assertTrue(fixture.client().run("unconfigured", CHAT, REQUEST).isEmpty());
            assertFalse(fixture.client().configured("unconfigured"));
            assertEquals(calls, received.size());
        }
        verify(providers, never()).complete(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void suppressesEscapedProviderKeyBeforeFinalizeAndDiscardsResultsAfterConfigurationChanges() throws Exception {
        installProvider(OWNER, "{\"kind\":\"EXPLAIN\",\"message\":\"\\u0070ersonal-upstream-test-secret\"}");
        try (var fixture = fixture(this::echo, Duration.ofSeconds(8))) {
            assertTrue(fixture.client().run(OWNER, CHAT, REQUEST).isEmpty());
        }
        assertEquals(List.of("PREPARE", "PROVIDER"), events);

        events.clear();
        installProvider(OWNER, ADVICE);
        try (var fixture = fixture(input -> {
            if ("FINALIZE".equals(input.path("stage").asText())) changed.set(true);
            return echo(input);
        }, Duration.ofSeconds(8))) {
            assertTrue(fixture.client().run(OWNER, CHAT, REQUEST).isEmpty());
        }
        assertEquals(List.of("PREPARE", "PROVIDER", "FINALIZE"), events);
    }

    @Test
    void rejectsModelAndFinalizationTamperingAndOnlyAcceptsAnUnmodifiedOrderedPreassessmentSubset() throws Exception {
        installProvider(OWNER, "{\"kind\":\"EXPLAIN\",\"kind\":\"CHANGE\",\"message\":\"说明\"}");
        try (var fixture = fixture(this::echo, Duration.ofSeconds(8))) {
            assertTrue(fixture.client().run(OWNER, CHAT, REQUEST).isEmpty());
        }
        assertEquals(List.of("PREPARE", "PROVIDER"), events);

        installProvider(OWNER, ADVICE);
        try (var fixture = fixture(input -> {
            var result = echo(input);
            if ("FINALIZE".equals(input.path("stage").asText())) {
                ((ObjectNode) result.path("value")).put("message", "workflow-modified");
            }
            return result;
        }, Duration.ofSeconds(8))) {
            assertTrue(fixture.client().run(OWNER, CHAT, REQUEST).isEmpty());
        }

        String item = "{\"knowledgePointId\":\"first\",\"result\":\"MISSED\"}";
        String other = "{\"knowledgePointId\":\"other\",\"result\":\"UNSURE\"}";
        installProvider(OWNER, "{\"items\":[" + item + "," + other + "," + item + "]}");
        try (var fixture = fixture(input -> {
            var result = echo(input);
            if ("FINALIZE".equals(input.path("stage").asText())) {
                var original = result.path("value").path("items");
                result.putObject("value").putArray("items").add(original.get(1));
            }
            return result;
        }, Duration.ofSeconds(8))) {
            assertEquals("other", fixture.client().run(OWNER, PREASSESS, REQUEST)
                .orElseThrow().at("/items/0/knowledgePointId").asText());
        }
        try (var fixture = fixture(input -> {
            var result = echo(input);
            if ("FINALIZE".equals(input.path("stage").asText())) {
                var original = result.path("value").path("items");
                result.putObject("value").putArray("items").add(original.get(0));
            }
            return result;
        }, Duration.ofSeconds(8))) {
            assertTrue(fixture.client().run(OWNER, PREASSESS, REQUEST).isEmpty());
        }
    }

    @Test
    void failsClosedOnOversizedOrStalledBodiesAndDoesNotRetry() throws Exception {
        installProvider(OWNER, ADVICE);
        try (var fixture = serve(Duration.ofSeconds(8), exchange -> {
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(new byte[(1 << 20) + 1]);
        })) {
            assertTrue(fixture.client().run(OWNER, CHAT, REQUEST).isEmpty());
        }

        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var fixture = serve(Duration.ofSeconds(1), exchange -> {
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        })) {
            assertTimeout(Duration.ofSeconds(3),
                () -> assertTrue(fixture.client().run(OWNER, CHAT, REQUEST).isEmpty()));
            assertEquals(0, started.getCount());
            release.countDown();
        } finally {
            release.countDown();
        }
        assertEquals(List.of("PREPARE", "PREPARE"), events);
        verify(providers, never()).complete(anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void changedGenerationBeforeProviderPreventsTheModelCallAndOtherOwnerKeepsOwnGeneration() throws Exception {
        installProvider(OWNER, ADVICE);
        try (var fixture = fixture(input -> {
            changed.set(true);
            return echo(input);
        }, Duration.ofSeconds(8))) {
            assertTrue(fixture.client().run(OWNER, CHAT, REQUEST).isEmpty());
        }
        verify(providers, never()).complete(anyString(), anyString(), anyString(), anyString(), anyInt());

        changed.set(false);
        installProvider("other-owner", ADVICE);
        try (var fixture = fixture(this::echo, Duration.ofSeconds(8))) {
            assertTrue(fixture.client().run("other-owner", CHAT, REQUEST).isPresent());
        }
        verify(providers).complete(eq("other-owner"), eq(GENERATION + "other-owner"), anyString(), anyString(), eq(64));
        assertNotEquals(received.getFirst().path("user"), received.getLast().path("user"));
    }

    @Test
    void classConsentMustMatchBeforePrepareAndNeverRetriesPersonalFailureWithClassKey() throws Exception {
        var selected = new ClassAiProviderService.ClassChoice("OPENAI", "class-generation");
        when(classes.eligible(OWNER, "actual-class")).thenReturn(Optional.of(selected));
        when(classes.consent(OWNER, "owned-record", selected.generation())).thenReturn("current-consent");
        when(classes.matchesConsent(OWNER, "owned-record", selected.generation(), "current-consent")).thenReturn(true);
        when(classes.allows(eq(OWNER), eq("actual-class"), eq(selected.generation()), anyString())).thenReturn(true);
        doAnswer(call -> {
            events.add("CLASS_PROVIDER");
            return Optional.of(ADVICE);
        }).when(classes).complete(eq(OWNER), eq("actual-class"), eq(selected.generation()), anyString(), anyString(), anyInt());

        try (var fixture = fixture(this::echo, Duration.ofSeconds(8))) {
            var client = fixture.client();
            assertEquals(Map.of("source", "CLASS", "enabled", true, "provider", "OPENAI", "classConsent", "current-consent"),
                client.source(OWNER, "actual-class", "owned-record"));
            for (String stale : List.of("", "last-consent")) {
                var denied = client.businessAccess(OWNER, "actual-class", "owned-record", stale);
                assertFalse(denied.available());
                assertTrue(denied.refreshAiSource());
                assertTrue(client.run(denied, CHAT, REQUEST).isEmpty());
            }
            assertTrue(events.isEmpty());
            var classAccess = client.businessAccess(OWNER, "actual-class", "owned-record", "current-consent");
            assertTrue(client.run(classAccess, CHAT, REQUEST).isPresent());
            assertEquals(List.of("PREPARE", "CLASS_PROVIDER", "FINALIZE"), events);

            when(providers.hasSettings(OWNER)).thenReturn(true);
            assertTrue(client.businessAccess(OWNER, "actual-class", "owned-record", "current-consent").refreshAiSource());
            assertFalse(client.businessAccess(OWNER, "actual-class", "owned-record", "").available());
            assertEquals(Map.of("source", "PERSONAL", "enabled", false), client.source(OWNER, "actual-class", "owned-record"));
            installProvider(OWNER, ADVICE);
            when(providers.complete(eq(OWNER), anyString(), anyString(), anyString(), anyInt())).thenReturn(Optional.empty());
            var personalAccess = client.businessAccess(OWNER, "actual-class", "owned-record", "");
            assertTrue(personalAccess.available());
            assertFalse(personalAccess.classKey());
            events.clear();
            assertTrue(client.run(personalAccess, CHAT, REQUEST).isEmpty());
            assertEquals(List.of("PREPARE"), events);
            verify(classes, times(1)).complete(anyString(), anyString(), anyString(), anyString(), anyString(), anyInt());
        }
    }

    @Test
    void revokingClassDuringPrepareSkipsModelAndDuringProviderSkipsFinalize() throws Exception {
        var access = new DifyWorkflow.BusinessAccess(OWNER, "actual-class", "class-generation", true, false);
        when(classes.allows(eq(OWNER), eq("actual-class"), eq("class-generation"), anyString()))
            .thenAnswer(call -> !changed.get());
        try (var fixture = fixture(input -> {
            changed.set(true);
            return echo(input);
        }, Duration.ofSeconds(8))) {
            assertTrue(fixture.client().run(access, CHAT, REQUEST).isEmpty());
            assertEquals(List.of("PREPARE"), events);
        }
        verify(classes, never()).complete(anyString(), anyString(), anyString(), anyString(), anyString(), anyInt());

        changed.set(false);
        events.clear();
        when(classes.complete(eq(OWNER), eq("actual-class"), eq("class-generation"), anyString(), anyString(), anyInt()))
            .thenAnswer(call -> {
                events.add("CLASS_PROVIDER");
                changed.set(true);
                return Optional.of(ADVICE);
            });
        try (var fixture = fixture(this::echo, Duration.ofSeconds(8))) {
            assertTrue(fixture.client().run(access, CHAT, REQUEST).isEmpty());
            assertEquals(List.of("PREPARE", "CLASS_PROVIDER"), events);
        }
    }

    private void installProvider(String owner, String model) {
        String generation = GENERATION + owner;
        when(providers.configured(owner)).thenReturn(true);
        when(providers.generation(owner)).thenReturn(Optional.of(generation));
        when(providers.allows(eq(owner), eq(generation), anyString()))
            .thenAnswer(call -> !changed.get() && !call.getArgument(2, String.class).contains(PROVIDER_KEY));
        doAnswer(call -> {
            events.add("PROVIDER");
            return Optional.of(model);
        }).when(providers).complete(eq(owner), eq(generation), anyString(), anyString(), anyInt());
    }

    private ObjectNode echo(JsonNode input) {
        var result = json.createObjectNode();
        String stage = input.path("stage").asText();
        result.put("stage", stage);
        result.put("operation", input.path("operation").asText());
        result.put("correlationId", input.path("correlation_id").asText());
        if ("PREPARE".equals(stage)) {
            result.put("system", "formal workflow prompt");
            result.put("user", input.path("request_json").asText());
            result.put("maxTokens", 64);
        } else if ("SUGGEST".equals(input.path("operation").asText())) {
            result.putObject("value").put("suggestion", input.path("model_text").asText());
        } else {
            try {
                result.set("value", json.readTree(input.path("model_text").asText()));
            } catch (IOException invalid) {
                throw new AssertionError(invalid);
            }
        }
        return result;
    }

    private Fixture fixture(UnaryOperator<ObjectNode> handler, Duration timeout) throws Exception {
        return serve(timeout, exchange -> {
            JsonNode input = received.getLast().path("inputs");
            byte[] encoded = json.writeValueAsBytes(Map.of("data", Map.of("status", "succeeded",
                "outputs", Map.of("result", json.writeValueAsString(handler.apply((ObjectNode) input))))));
            exchange.sendResponseHeaders(200, encoded.length);
            exchange.getResponseBody().write(encoded);
        });
    }

    private Fixture serve(Duration timeout, Response response) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/workflows/run", exchange -> {
            try (exchange) {
                var request = json.readTree(exchange.getRequestBody());
                received.add(request);
                headers.add(exchange.getRequestHeaders().getFirst("Authorization"));
                events.add(request.at("/inputs/stage").asText());
                response.send(exchange);
            }
        });
        server.start();
        var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/workflows/run");
        return new Fixture(server, new DifyWorkflow(json, providers, classes, WORKFLOW_KEY, uri, timeout));
    }

    @FunctionalInterface
    private interface Response {
        void send(HttpExchange exchange) throws IOException;
    }

    private record Fixture(HttpServer server, DifyWorkflow client) implements AutoCloseable {
        @Override public void close() { server.stop(0); }
    }
}
