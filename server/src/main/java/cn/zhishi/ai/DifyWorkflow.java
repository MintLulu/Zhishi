package cn.zhishi.ai;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class DifyWorkflow {
    private static final Logger log = LoggerFactory.getLogger(DifyWorkflow.class);
    private final ObjectMapper json;
    private final String url;
    private final String key;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    public DifyWorkflow(ObjectMapper json,
                        @Value("${app.f3-dify-url}") String url,
                        @Value("${app.f3-dify-key}") String key) {
        this.json = json;
        this.url = url;
        this.key = key;
    }

    public boolean configured() {
        return !url.isBlank() && !key.isBlank();
    }

    public String anonymousUser(String studentId) {
        return UUID.nameUUIDFromBytes(("zhishi-f3:" + key + ":" + studentId)
            .getBytes(StandardCharsets.UTF_8)).toString();
    }

    public Optional<JsonNode> run(String anonymousUser, Map<String, ?> input) {
        if (!configured()) return Optional.empty();
        try {
            String payload = json.writeValueAsString(input);
            if (payload.length() > 96_000) return Optional.empty();
            String body = json.writeValueAsString(Map.of(
                "inputs", Map.of("request_json", payload),
                "response_mode", "blocking",
                "user", anonymousUser
            ));
            var request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(35))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
            var reply = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (reply.statusCode() / 100 != 2 || reply.body().length() > 300_000) {
                log.warn("F3 workflow unavailable (HTTP {})", reply.statusCode());
                return Optional.empty();
            }
            var reader = json.reader().with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
            var data = reader.readTree(reply.body()).path("data");
            var output = data.at("/outputs/result");
            if (!"succeeded".equals(data.path("status").asText()) || !output.isTextual()) {
                return Optional.empty();
            }
            JsonNode result = reader.readTree(output.asText());
            return result != null && result.isObject() ? Optional.of(result) : Optional.empty();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            log.warn("F3 workflow unavailable ({})", failure.getClass().getSimpleName());
        }
        return Optional.empty();
    }
}
