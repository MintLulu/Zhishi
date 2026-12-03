package cn.zhishi.ai;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class DifyWorkflow {
    public enum Operation {
        PREASSESS(16_384), CHAT(768), SUGGEST(1024);

        private final int maxTokens;

        Operation(int maxTokens) {
            this.maxTokens = maxTokens;
        }

        private int budget(int workflowBudget, Map<String, ?> request) {
            if (this != PREASSESS) return workflowBudget;
            int points = request.get("points") instanceof List<?> list ? Math.min(list.size(), 100) : 0;
            return Math.min(workflowBudget, 512 + 160 * points);
        }
    }

    private static final URI CLOUD_WORKFLOW = URI.create("https://api.dify.ai/v1/workflows/run");
    private static final int REQUEST_LIMIT = 96_000;
    private static final int MODEL_TEXT_LIMIT = 300_000;
    private static final int RESULT_LIMIT = 400_000;
    private static final int RESPONSE_BYTES_LIMIT = 1 << 20;
    private static final int PROMPT_LIMIT = 12_000;
    private static final Logger log = LoggerFactory.getLogger(DifyWorkflow.class);
    private static final Set<String> PREPARE_FIELDS = Set.of(
        "stage", "operation", "correlationId", "system", "user", "maxTokens");
    private static final Set<String> FINALIZE_FIELDS = Set.of("stage", "operation", "correlationId", "value");
    private static final Pattern JSON_ESCAPE = Pattern.compile("\\\\(?:u([0-9a-fA-F]{4})|([\"\\\\/bfnrt]))");
    private final ObjectMapper json;
    private final ObjectReader strict;
    private final AiProviderService providers;
    private final URI url;
    private final String workflowKey;
    private final Duration phaseTimeout;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    @Autowired
    public DifyWorkflow(ObjectMapper json, AiProviderService providers,
                        @Value("${app.ai-dify-workflow-key:}") String workflowKey) {
        this(json, providers, workflowKey, CLOUD_WORKFLOW, Duration.ofSeconds(8));
    }

    DifyWorkflow(ObjectMapper json, AiProviderService providers, String workflowKey, URI url, Duration phaseTimeout) {
        this.json = json;
        this.strict = json.reader().with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.providers = providers;
        this.workflowKey = workflowKey;
        this.url = url;
        this.phaseTimeout = phaseTimeout;
    }

    public boolean configured(String owner) {
        return !workflowKey.isBlank() && providers.configured(owner);
    }

    public Optional<JsonNode> run(String owner, Operation operation, Map<String, ?> input) {
        if (workflowKey.isBlank() || input.containsKey("operation")) return Optional.empty();
        var generation = providers.generation(owner);
        if (generation.isEmpty()) return Optional.empty();

        try {
            String request = json.writeValueAsString(input);
            String binding = generation.get();
            if (request.length() > REQUEST_LIMIT || !providers.allows(owner, binding, keyCheck(request, strict.readTree(request)))) {
                return Optional.empty();
            }

            var run = new Invocation(operation, UUID.randomUUID().toString(), anonymousUser(owner), request);
            var prepared = phase(run, "PREPARE", "");
            String system = text(prepared, "system");
            JsonNode maxTokens = prepared.path("maxTokens");
            if (!fields(prepared, PREPARE_FIELDS) || system.isBlank() || system.length() > PROMPT_LIMIT
                    || !request.equals(text(prepared, "user")) || !maxTokens.isIntegralNumber()
                    || !maxTokens.canConvertToInt() || maxTokens.intValue() < 1 || maxTokens.intValue() > operation.maxTokens
                    || !providers.allows(owner, binding, keyCheck(system, null))) {
                return Optional.empty();
            }

            var model = providers.complete(owner, binding, system, request, operation.budget(maxTokens.intValue(), input));
            if (model.isEmpty() || model.get().isBlank() || model.get().length() > MODEL_TEXT_LIMIT) {
                return Optional.empty();
            }
            String modelText = model.get();
            JsonNode original = operation == Operation.SUGGEST ? null : strict.readTree(modelText);
            if (operation != Operation.SUGGEST && (original == null || !original.isObject())) {
                return Optional.empty();
            }
            if (!providers.allows(owner, binding, keyCheck(modelText, original))) return Optional.empty();

            var finalized = phase(run, "FINALIZE", modelText);
            JsonNode value = finalized.path("value");
            if (!fields(finalized, FINALIZE_FIELDS) || !sameOutput(operation, modelText, original, value)
                    || !providers.allows(owner, binding, keyCheck("", value))) {
                return Optional.empty();
            }
            return Optional.of(value);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            log.warn("AI workflow unavailable ({})", failure.getClass().getSimpleName());
        }
        return Optional.empty();
    }

    private JsonNode phase(Invocation run, String stage, String modelText) throws Exception {
        String body = json.writeValueAsString(Map.of(
            "inputs", Map.of("stage", stage, "operation", run.operation().name(),
                "correlation_id", run.id(), "request_json", run.request(), "model_text", modelText),
            "response_mode", "blocking",
            "user", run.anonymousUser()
        ));
        var request = HttpRequest.newBuilder(url)
            .timeout(phaseTimeout)
            .header("Authorization", "Bearer " + workflowKey)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        long deadline = System.nanoTime() + phaseTimeout.toNanos();
        var pending = http.sendAsync(request, info -> new LimitedBody());
        byte[] bytes;
        try {
            var reply = pending.get(Math.max(1L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (reply.statusCode() / 100 != 2) {
                log.warn("AI workflow unavailable (HTTP {})", reply.statusCode());
                return json.missingNode();
            }
            bytes = reply.body();
        } finally {
            if (!pending.isDone()) pending.cancel(true);
        }

        JsonNode envelope = strict.readTree(bytes);
        var data = envelope.path("data");
        var resultText = data.at("/outputs/result");
        if (!"succeeded".equals(text(data, "status")) || !resultText.isTextual()
                || resultText.textValue().length() > RESULT_LIMIT) return json.missingNode();
        JsonNode result = strict.readTree(resultText.textValue());
        if (result != null && result.isObject() && stage.equals(text(result, "stage"))
                && run.operation().name().equals(text(result, "operation"))
                && run.id().equals(text(result, "correlationId"))) return result;
        return json.missingNode();
    }

    private static boolean sameOutput(Operation operation, String modelText, JsonNode original, JsonNode value) {
        if (!value.isObject()) return false;
        return switch (operation) {
            case CHAT -> value.equals(original);
            case SUGGEST -> fields(value, Set.of("suggestion")) && modelText.equals(text(value, "suggestion"));
            case PREASSESS -> unmodifiedSubset(original, value);
        };
    }

    private static boolean unmodifiedSubset(JsonNode original, JsonNode value) {
        if (!fields(original, Set.of("items")) || !fields(value, Set.of("items"))) return false;
        var originalItems = original.path("items");
        var finalItems = value.path("items");
        if (!originalItems.isArray() || !finalItems.isArray() || finalItems.size() > originalItems.size()) return false;

        var counts = new HashMap<String, Integer>();
        for (var originalItem : originalItems) {
            String id = text(originalItem, "knowledgePointId");
            if (!id.isEmpty()) counts.merge(id, 1, Integer::sum);
        }
        var nextOriginal = originalItems.elements();
        for (var item : finalItems) {
            if (counts.getOrDefault(text(item, "knowledgePointId"), 0) != 1) return false;
            boolean found = false;
            while (nextOriginal.hasNext() && !found) {
                found = item.equals(nextOriginal.next());
            }
            if (!found) return false;
        }
        return true;
    }

    private static boolean fields(JsonNode object, Set<String> expected) {
        var actual = new HashSet<String>();
        object.fieldNames().forEachRemaining(actual::add);
        return object.isObject() && actual.equals(expected);
    }

    private static String text(JsonNode object, String key) {
        var value = object.path(key);
        return value.isTextual() ? value.textValue() : "";
    }

    private static String keyCheck(String raw, JsonNode decoded) {
        var checked = new StringBuilder(raw);
        if (decoded == null) {
            addDecoded(checked, raw);
        } else {
            addDecoded(checked, decoded);
        }
        return checked.toString();
    }

    private static void addDecoded(StringBuilder result, JsonNode node) {
        if (node.isObject()) {
            node.properties().forEach(entry -> {
                addDecoded(result, entry.getKey());
                addDecoded(result, entry.getValue());
            });
        } else if (node.isArray()) {
            node.forEach(item -> addDecoded(result, item));
        } else if (node.isTextual()) {
            addDecoded(result, node.textValue());
        }
    }

    private static void addDecoded(StringBuilder result, String text) {
        result.append('\n').append(text);
        String unescaped = JSON_ESCAPE.matcher(text).replaceAll(match -> Matcher.quoteReplacement(unescape(match)));
        if (!text.equals(unescaped)) result.append('\n').append(unescaped);
    }

    private static String unescape(MatchResult match) {
        if (match.group(1) != null) return String.valueOf((char) Integer.parseInt(match.group(1), 16));
        return switch (match.group(2)) {
            case "b" -> "\b";
            case "f" -> "\f";
            case "n" -> "\n";
            case "r" -> "\r";
            case "t" -> "\t";
            default -> match.group(2);
        };
    }

    private String anonymousUser(String owner) {
        return UUID.nameUUIDFromBytes(("zhishi-byok:" + workflowKey + ":" + owner)
            .getBytes(StandardCharsets.UTF_8)).toString();
    }

    private record Invocation(Operation operation, String id, String anonymousUser, String request) {}

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override public CompletionStage<byte[]> getBody() {
            return body;
        }

        @Override public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > RESPONSE_BYTES_LIMIT - bytes.size()) {
                    body.completeExceptionally(new IOException("AI workflow response exceeds the byte limit"));
                    subscription.cancel();
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
        }

        @Override public void onError(Throwable failure) {
            body.completeExceptionally(failure);
        }

        @Override public void onComplete() {
            body.complete(bytes.toByteArray());
        }
    }
}
