package cn.zhishi.ai;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.DefaultHttpClientConnectionOperator;
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.routing.DefaultRoutePlanner;
import org.apache.hc.client5.http.io.DetachedSocketFactory;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.pool.PoolConcurrencyPolicy;
import org.apache.hc.core5.pool.PoolReusePolicy;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Component;

@Component
public class ByokTransport implements AutoCloseable {
    private static final Duration DEADLINE = Duration.ofSeconds(24);
    private static final int MAX_CONCURRENT = 4;
    private static final int MAX_REQUEST_BYTES = 384_000;
    static final int MAX_RESPONSE_BYTES = 300_000;
    private static final Pattern VALID_KEY = Pattern.compile("[!-~]{1,2048}");
    private final ObjectMapper json;
    private final ObjectReader strictReader;
    private final CloseableHttpClient client;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, MAX_CONCURRENT, 30L, TimeUnit.SECONDS,
        new SynchronousQueue<>(), Thread.ofPlatform().daemon().name("byok-provider-", 0).factory());

    public ByokTransport(ObjectMapper json) {
        this.json = json;
        this.strictReader = json.reader().with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.client = newClient(new ByokEndpoint.PublicDnsResolver(InetAddress::getAllByName),
            ignored -> new Socket(Proxy.NO_PROXY));
    }

    public Optional<String> complete(String protocol, URI endpoint, String model, String key,
                                     String system, String user, int maxTokens) {
        return complete(protocol, endpoint, model, key, system, user, maxTokens, DEADLINE);
    }

    public Optional<String> complete(String protocol, URI endpoint, String model, String key,
                                     String system, String user, int maxTokens, Duration timeout) {
        return completeIfAuthorized(protocol, endpoint, model, key, system, user, maxTokens, timeout, () -> true);
    }

    Optional<String> completeIfAuthorized(String protocol, URI endpoint, String model, String key,
                                          String system, String user, int maxTokens, BooleanSupplier authorized) {
        return completeIfAuthorized(protocol, endpoint, model, key, system, user, maxTokens, DEADLINE, authorized);
    }

    private Optional<String> completeIfAuthorized(String protocol, URI endpoint, String model, String key,
                                                  String system, String user, int maxTokens, Duration timeout,
                                                  BooleanSupplier authorized) {
        long started = System.nanoTime();
        try {
            HttpPost request = request(protocol, endpoint, model, key, system, user, maxTokens);
            Duration cap = timeout.compareTo(DEADLINE) < 0 ? timeout : DEADLINE;
            Duration remaining = cap.minusNanos(System.nanoTime() - started);
            return withDeadline(request, () -> {
                if (!authorized.getAsBoolean()) return Optional.<String>empty();
                byte[] body = client.execute(request, ByokTransport::readResponse);
                return parse(protocol, body, key);
            }, remaining).flatMap(result -> result);
        } catch (IOException | IllegalArgumentException failure) {
            return Optional.empty();
        }
    }

    HttpPost request(String protocol, URI endpoint, String model, String key,
                     String system, String user, int maxTokens) throws IOException {
        URI normalized = ByokEndpoint.parse(protocol, endpoint.toString());
        if (key == null || !VALID_KEY.matcher(key).matches() || maxTokens < 1
                || (long) system.length() + user.length() > MAX_REQUEST_BYTES) {
            throw new IllegalArgumentException("Invalid provider request");
        }
        boolean anthropic = ByokEndpoint.ANTHROPIC_MESSAGES.equals(protocol);
        var body = new LinkedHashMap<String, Object>();
        body.put("model", model);
        body.put("stream", false);
        boolean deepSeek = ByokEndpoint.isDeepSeek(normalized);
        String budgetField = anthropic || deepSeek ? "max_tokens" : "max_completion_tokens";
        boolean gpt4Turbo = !anthropic && ("gpt-4-turbo".equals(model) || "gpt-4-turbo-2024-04-09".equals(model));
        body.put(budgetField, gpt4Turbo ? Math.min(maxTokens, 4_096) : maxTokens);
        var userMessage = Map.of("role", "user", "content", user);
        if (anthropic) {
            body.put("system", system);
            body.put("messages", List.of(userMessage));
        } else {
            body.put("messages", List.of(Map.of("role", "system", "content", system), userMessage));
        }
        if (deepSeek) body.put("thinking", Map.of("type", "disabled"));

        byte[] payload = json.writeValueAsBytes(body);
        if (payload.length > MAX_REQUEST_BYTES) throw new IllegalArgumentException("Provider request too large");
        var request = new HttpPost(normalized);
        request.setHeader("Accept", "application/json");
        if (anthropic) {
            request.setHeader("x-api-key", key);
            request.setHeader("anthropic-version", "2023-06-01");
        } else {
            request.setHeader("Authorization", "Bearer " + key);
        }
        request.setEntity(new ByteArrayEntity(payload, ContentType.APPLICATION_JSON));
        return request;
    }

    <T> Optional<T> withDeadline(HttpPost request, Callable<T> operation, Duration remaining) {
        if (remaining.isNegative() || remaining.isZero()) return Optional.empty();
        Future<T> worker;
        try {
            worker = workers.submit(operation);
        } catch (RejectedExecutionException busy) {
            return Optional.empty();
        }
        try {
            return Optional.of(worker.get(remaining.toNanos(), TimeUnit.NANOSECONDS));
        } catch (InterruptedException interrupted) {
            request.cancel();
            worker.cancel(true);
            Thread.currentThread().interrupt();
        } catch (TimeoutException timedOut) {
            request.cancel();
            worker.cancel(true);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof ClassAiDailyUsage.Exhausted exhausted) throw exhausted;
            return Optional.empty();
        }
        return Optional.empty();
    }

    static byte[] readResponse(ClassicHttpResponse response) throws IOException {
        var entity = response.getEntity();
        if (response.getCode() / 100 != 2 || entity == null || entity.getContentLength() > MAX_RESPONSE_BYTES) {
            throw new IOException("Provider response unavailable");
        }
        byte[] body = entity.getContent().readNBytes(MAX_RESPONSE_BYTES + 1);
        if (body.length > MAX_RESPONSE_BYTES) throw new IOException("Provider response too large");
        return body;
    }

    Optional<String> parse(String protocol, byte[] body, String key) {
        if (new String(body, StandardCharsets.UTF_8).contains(key)) return Optional.empty();
        JsonNode root;
        try {
            root = strictReader.readTree(body);
        } catch (IOException malformed) {
            return Optional.empty();
        }
        if (root == null || !root.isObject() || root.hasNonNull("error") || containsKey(root, key)) return Optional.empty();
        String text = switch (protocol) {
            case ByokEndpoint.OPENAI_CHAT_COMPLETIONS -> openAiText(root);
            case ByokEndpoint.ANTHROPIC_MESSAGES -> anthropicText(root);
            default -> "";
        };
        return text.isBlank() || text.contains(key) ? Optional.empty() : Optional.of(text);
    }

    private static String openAiText(JsonNode root) {
        JsonNode choices = root.path("choices");
        if (!choices.isArray() || choices.size() != 1) return "";
        JsonNode choice = choices.get(0);
        JsonNode message = choice.path("message");
        JsonNode toolCalls = message.path("tool_calls");
        if (!"stop".equals(choice.path("finish_reason").textValue())
                || !"assistant".equals(message.path("role").textValue())
                || !message.path("content").isTextual() || message.hasNonNull("refusal") || message.hasNonNull("function_call")
                || !(toolCalls.isMissingNode() || toolCalls.isNull() || toolCalls.isArray() && toolCalls.isEmpty())) {
            return "";
        }
        return message.path("content").textValue();
    }

    private static String anthropicText(JsonNode root) {
        JsonNode blocks = root.path("content");
        if (!"message".equals(root.path("type").textValue()) || !"assistant".equals(root.path("role").textValue())
                || !"end_turn".equals(root.path("stop_reason").textValue()) || !blocks.isArray()) return "";
        var text = new StringBuilder();
        for (JsonNode block : blocks) {
            String type = block.path("type").textValue();
            if ("thinking".equals(type) || "redacted_thinking".equals(type)) continue;
            JsonNode value = block.path("text");
            if (!"text".equals(type) || !value.isTextual()) return "";
            text.append(value.textValue());
        }
        return text.toString();
    }

    private static boolean containsKey(JsonNode node, String key) {
        if (node.isTextual()) return node.textValue().contains(key);
        for (var field : node.properties()) {
            if (field.getKey().contains(key) || containsKey(field.getValue(), key)) return true;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                if (containsKey(item, key)) return true;
            }
        }
        return false;
    }

    static CloseableHttpClient newClient(DnsResolver resolver, DetachedSocketFactory directSocket) {
        var tls = DefaultClientTlsStrategy.createDefault();
        var operator = new DefaultHttpClientConnectionOperator(directSocket, null, resolver,
            scheme -> "https".equals(scheme) ? tls : null);
        var factory = ManagedHttpClientConnectionFactory.builder().http1Config(
            Http1Config.custom().setMaxHeaderCount(64).setMaxLineLength(8192).build()).build();
        var connections = new PoolingHttpClientConnectionManager(operator, PoolConcurrencyPolicy.STRICT,
            PoolReusePolicy.LIFO, TimeValue.NEG_ONE_MILLISECOND, factory);
        connections.setMaxTotal(MAX_CONCURRENT);
        connections.setDefaultMaxPerRoute(MAX_CONCURRENT);
        connections.setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(4))
            .setSocketTimeout(Timeout.ofSeconds(20)).build());
        return HttpClients.custom().setConnectionManager(connections)
            .setRoutePlanner(new DefaultRoutePlanner(null))
            .setConnectionReuseStrategy((request, response, context) -> false)
            .setDefaultRequestConfig(RequestConfig.custom().setAuthenticationEnabled(false)
                .setConnectionRequestTimeout(Timeout.ofSeconds(1)).setResponseTimeout(Timeout.ofSeconds(20)).build())
            .disableRedirectHandling().disableAutomaticRetries().disableContentCompression()
            .disableAuthCaching().disableCookieManagement().build();
    }

    @Override
    public void close() {
        workers.shutdownNow();
        client.close(CloseMode.IMMEDIATE);
    }
}
