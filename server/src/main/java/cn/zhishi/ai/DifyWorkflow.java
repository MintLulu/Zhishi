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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Objects;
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
import java.util.function.Predicate;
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
        PREASSESS(16_384), CHAT(768), SUGGEST(1024), EXAM_TURN(768), EXAM_EVAL(4096);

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
    private final ClassAiProviderService classes;
    private final URI url;
    private final String workflowKey;
    private final Duration phaseTimeout;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    @Autowired
    DifyWorkflow(ObjectMapper json, AiProviderService providers, ClassAiProviderService classes,
                 @Value("${app.ai-dify-workflow-key:}") String workflowKey) {
        this(json, providers, classes, workflowKey, CLOUD_WORKFLOW, Duration.ofSeconds(8));
    }

    DifyWorkflow(ObjectMapper json, AiProviderService providers, String workflowKey, URI url, Duration phaseTimeout) {
        this(json, providers, null, workflowKey, url, phaseTimeout);
    }

    DifyWorkflow(ObjectMapper json, AiProviderService providers, ClassAiProviderService classes,
                 String workflowKey, URI url, Duration phaseTimeout) {
        this.json = json;
        this.strict = json.reader().with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.providers = providers;
        this.classes = classes;
        this.workflowKey = workflowKey;
        this.url = url;
        this.phaseTimeout = phaseTimeout;
    }

    public boolean appConfigured() {
        return !workflowKey.isBlank();
    }

    public boolean configured(String owner) {
        return appConfigured() && providers.configured(owner);
    }

    public Map<String,Object> source(String owner, String classId, String recitationId) {
        if (providers.hasSettings(owner)) {
            return Map.of("source", "PERSONAL", "enabled", configured(owner));
        }
        var selected = classes.eligible(owner, classId);
        if (selected.isEmpty()) return Map.of("source", "NONE", "enabled", false);
        var choice = selected.get();
        boolean enabled = appConfigured() && choice.generation() != null;
        var source = new HashMap<String,Object>();
        source.put("source", "CLASS");
        source.put("provider", choice.provider());
        source.put("enabled", enabled);
        if (enabled) source.put("classConsent", classes.consent(owner, recitationId, choice.generation()));
        return source;
    }

    public Map<String,Object> assessmentSources(String owner, String recitationId, boolean materialAccessible) {
        var options=new ArrayList<Map<String,Object>>();
        var personal=new LinkedHashMap<String,Object>();
        personal.put("source","PERSONAL");
        personal.put("enabled",materialAccessible && configured(owner));
        if (providers.hasSettings(owner)) personal.put("provider",providers.providerName(owner));
        options.add(personal);
        if (materialAccessible) {
            for (var classroom : classes.studentClasses(owner)) {
                String classId=(String)classroom.get("id");
                classes.eligible(owner,classId).ifPresent(choice -> {
                    var option=new LinkedHashMap<String,Object>();
                    option.put("source","CLASS");
                    option.put("classId",classId);
                    option.put("className",classroom.get("name"));
                    option.put("provider",choice.provider());
                    boolean enabled=appConfigured() && choice.generation()!=null;
                    option.put("enabled",enabled);
                    if (enabled) option.put("classConsent",classes.consent(owner,recitationId,choice.generation()));
                    options.add(option);
                });
            }
        }
        var preference=classes.preference(owner);
        var selected=options.stream().filter(option -> option.get("source").equals(preference.get("source"))
            && Objects.equals(option.get("classId"),preference.get("classId"))).findFirst()
            .orElse(Map.of("source","NONE","enabled",false));
        var response=new LinkedHashMap<>(selected);
        response.put("options",options);
        response.put("preference",preference);
        return response;
    }

    public BusinessAccess explicitAccess(String owner, String requested, String classId, String recordId, String consent) {
        if ("PERSONAL".equals(requested)) {
            return new BusinessAccess(owner,null,appConfigured()?providers.generation(owner).orElse(null):null,false,false);
        }
        var selected=appConfigured()?classes.eligible(owner,classId):Optional.<ClassAiProviderService.ClassChoice>empty();
        String generation=selected.map(ClassAiProviderService.ClassChoice::generation).orElse(null);
        boolean allowed=generation!=null && classes.matchesConsent(owner,recordId,generation,consent);
        return new BusinessAccess(owner,classId,allowed?generation:null,true,!allowed);
    }

    public Map<String,Object> preference(String owner) {
        return classes.preferenceWithEligibility(owner);
    }

    public Map<String,Object> setPreference(String owner, String source, String classId) {
        return classes.setPreference(owner,source,classId);
    }

    public BusinessAccess businessAccess(String owner, String classId, String recitationId, String consent) {
        boolean submitted = consent != null && !consent.isEmpty();
        if (!appConfigured()) return new BusinessAccess(owner, null, null, false, submitted);
        if (providers.hasSettings(owner)) {
            return new BusinessAccess(owner, null, submitted ? null : providers.generation(owner).orElse(null),
                false, submitted);
        }
        var choice = classes.eligible(owner, classId);
        if (choice.isEmpty() || choice.get().generation() == null) {
            return new BusinessAccess(owner, classId, null, true, submitted);
        }
        String generation = choice.get().generation();
        boolean accepted = classes.matchesConsent(owner, recitationId, generation, consent);
        return new BusinessAccess(owner, classId, accepted ? generation : null, true, !accepted);
    }

    public record BusinessAccess(String owner, String classId, String generation, boolean classKey,
                                 boolean refreshAiSource) {
        public boolean available() { return generation != null; }
    }

    public Map<String,String> usedSource(BusinessAccess access) {
        return access.classKey()
            ? Map.of("source","CLASS","classId",access.classId(),"className",classes.className(access.classId()))
            : Map.of("source","PERSONAL");
    }

    public Optional<JsonNode> run(BusinessAccess access, Operation operation, Map<String, ?> input) {
        if (!access.available()) return Optional.empty();
        if (!access.classKey()) return runPersonal(access.owner(), access.generation(), operation, input);

        return run(access.owner(), operation, input,
            payload -> classes.allows(access.owner(), access.classId(), access.generation(), payload),
            (system, user, maxTokens) ->
                classes.complete(access.owner(), access.classId(), access.generation(), system, user, maxTokens));
    }

    public Optional<JsonNode> run(String owner, Operation operation, Map<String, ?> input) {
        if (!appConfigured() || input.containsKey("operation")) return Optional.empty();
        return providers.generation(owner).flatMap(generation -> runPersonal(owner, generation, operation, input));
    }

    private Optional<JsonNode> runPersonal(String owner, String generation, Operation operation, Map<String, ?> input) {
        return run(owner, operation, input,
            payload -> providers.allows(owner, generation, payload),
            (system, user, maxTokens) -> providers.complete(owner, generation, system, user, maxTokens));
    }

    private interface ProviderCall {
        Optional<String> complete(String system, String user, int maxTokens);
    }

    private Optional<JsonNode> run(String owner, Operation operation, Map<String, ?> input,
                                   Predicate<String> allows, ProviderCall provider) {
        if (!appConfigured() || input.containsKey("operation")) return Optional.empty();
        try {
            String request = json.writeValueAsString(input);
            if (request.length() > REQUEST_LIMIT || !allows.test(keyCheck(request, strict.readTree(request)))) {
                return Optional.empty();
            }

            var run = new Invocation(operation, UUID.randomUUID().toString(), anonymousUser(owner), request);
            var prepared = phase(run, "PREPARE", "");
            String system = text(prepared, "system");
            JsonNode maxTokens = prepared.path("maxTokens");
            if (!fields(prepared, PREPARE_FIELDS) || system.isBlank() || system.length() > PROMPT_LIMIT
                    || !request.equals(text(prepared, "user")) || !maxTokens.isIntegralNumber()
                    || !maxTokens.canConvertToInt() || maxTokens.intValue() < 1 || maxTokens.intValue() > operation.maxTokens
                    || !allows.test(keyCheck(system, null))) {
                return Optional.empty();
            }

            var model = provider.complete(system, request, operation.budget(maxTokens.intValue(), input));
            if (model.isEmpty() || model.get().isBlank() || model.get().length() > MODEL_TEXT_LIMIT) {
                return Optional.empty();
            }
            String modelText = model.get();
            JsonNode original = operation == Operation.SUGGEST ? null : strict.readTree(modelText);
            if (operation != Operation.SUGGEST && (original == null || !original.isObject())) {
                return Optional.empty();
            }
            if (!allows.test(keyCheck(modelText, original))) return Optional.empty();

            var finalized = phase(run, "FINALIZE", modelText);
            JsonNode value = finalized.path("value");
            if (!fields(finalized, FINALIZE_FIELDS) || !sameOutput(operation, modelText, original, value)
                    || !allows.test(keyCheck("", value))) {
                return Optional.empty();
            }
            return Optional.of(value);
        } catch (ClassAiDailyUsage.Exhausted exhausted) {
            throw exhausted;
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
            case EXAM_TURN, EXAM_EVAL -> value.equals(original);
        };
    }

    private static boolean unmodifiedSubset(JsonNode original, JsonNode value) {
        var permitted=Set.of("items","feedback","followups");
        for (var node : List.of(original,value)) {
            if (!node.isObject() || !node.has("items")) return false;
            var names=node.fieldNames();
            while (names.hasNext()) if (!permitted.contains(names.next())) return false;
        }
        for (String field : List.of("feedback","followups")) {
            if (!original.path(field).equals(value.path(field))) return false;
        }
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
