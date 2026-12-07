package cn.zhishi.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.io.entity.InputStreamEntity;
import org.apache.hc.core5.http.message.BasicClassicHttpResponse;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ByokTransportTest {
    private static final String CHAT = "OPENAI_CHAT_COMPLETIONS";
    private static final String MESSAGES = "ANTHROPIC_MESSAGES";
    private static final String KEY = "fixture-secret";
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void validatesBeforeCountingAndPropagatesTheClassLimitFromTheTransportWorker() {
        try (var transport = new ByokTransport(json)) {
            var endpoint = URI.create("https://api.openai.com/v1/chat/completions");
            var attempts = new AtomicInteger();
            java.util.function.BooleanSupplier exhausted = () -> {
                attempts.incrementAndGet();
                throw new ClassAiDailyUsage.Exhausted();
            };
            assertTrue(transport.completeIfAuthorized(CHAT, endpoint, "model", KEY, "system", "user", 0, exhausted).isEmpty());
            assertEquals(0, attempts.get());
            var error = assertThrows(ClassAiDailyUsage.Exhausted.class,
                () -> transport.completeIfAuthorized(CHAT, endpoint, "model", KEY, "system", "user", 1, exhausted));
            assertEquals(429, error.status);
            assertEquals(1, attempts.get());
        }
    }

    @Test
    void emitsNativeRequestsForTheExactProviderEndpoints() throws Exception {
        try (var transport = new ByokTransport(json)) {
            var openAi = transport.request(CHAT, URI.create("https://api.openai.com/v1/chat/completions"),
                "openai-test", KEY, "system", "user", 128);
            assertEquals("https://api.openai.com/v1/chat/completions", openAi.getUri().toString());
            assertEquals("Bearer " + KEY, openAi.getFirstHeader("Authorization").getValue());
            assertNull(openAi.getFirstHeader("x-api-key"));
            var chat = json.readTree(EntityUtils.toByteArray(openAi.getEntity()));
            assertEquals("openai-test", chat.get("model").asText());
            assertEquals("system", chat.at("/messages/0/content").asText());
            assertEquals("user", chat.at("/messages/1/content").asText());
            assertEquals(128, chat.get("max_completion_tokens").asInt());
            assertFalse(chat.has("thinking"));
            assertFalse(chat.has("response_format"));

            var anthropic = transport.request(MESSAGES, URI.create("https://api.deepseek.com/anthropic/v1/messages"),
                "deepseek-flash", KEY, "system", "user", 128);
            assertEquals("https://api.deepseek.com/anthropic/v1/messages", anthropic.getUri().toString());
            assertEquals(KEY, anthropic.getFirstHeader("x-api-key").getValue());
            assertEquals("2023-06-01", anthropic.getFirstHeader("anthropic-version").getValue());
            assertNull(anthropic.getFirstHeader("Authorization"));
            var message = json.readTree(EntityUtils.toByteArray(anthropic.getEntity()));
            assertEquals("system", message.get("system").asText());
            assertEquals("user", message.at("/messages/0/content").asText());
            assertEquals("disabled", message.at("/thinking/type").asText());
            assertEquals(128, message.get("max_tokens").asInt());
            assertFalse(message.has("output_config"));

            var deepSeekChat = transport.request(CHAT, URI.create("https://api.deepseek.com/chat/completions"),
                "deepseek-flash", KEY, "system", "user", 128);
            var deepSeek = json.readTree(EntityUtils.toByteArray(deepSeekChat.getEntity()));
            assertEquals("disabled", deepSeek.at("/thinking/type").asText());
            assertEquals(128, deepSeek.get("max_tokens").asInt());
            assertFalse(deepSeek.has("response_format"));
        }
    }

    @Test
    void usesModernCompletionBudgetOnCompatibleGatewaysAndCapsKnownTurboModels() throws Exception {
        try (var transport = new ByokTransport(json)) {
            var gateway = URI.create("https://gateway.example.com/v1/chat/completions");
            var reasoning = transport.request(CHAT, gateway, "o3-mini", KEY, "system", "user", 5_312);
            var reasoningBody = json.readTree(EntityUtils.toByteArray(reasoning.getEntity()));
            assertEquals(5_312, reasoningBody.path("max_completion_tokens").asInt());
            assertFalse(reasoningBody.has("max_tokens"));

            var turbo = transport.request(CHAT, gateway, "gpt-4-turbo-2024-04-09", KEY, "system", "user", 5_312);
            var turboBody = json.readTree(EntityUtils.toByteArray(turbo.getEntity()));
            assertEquals(4_096, turboBody.path("max_completion_tokens").asInt());
        }
    }

    @Test
    void parsesOnlyUnambiguousCompletedNativeResponses() throws Exception {
        try (var transport = new ByokTransport(json)) {
            String chat = """
                {"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"final","refusal":null}}]}
                """;
            assertEquals("final", transport.parse(CHAT, bytes(chat), KEY).orElseThrow());
            assertTrue(transport.parse(CHAT, bytes(chat.replace("stop", "length")), KEY).isEmpty());
            assertTrue(transport.parse(CHAT, bytes(chat.replace("null", "\"refused\"")), KEY).isEmpty());
            assertTrue(transport.parse(CHAT, bytes(chat.replace("\"refusal\":null", "\"tool_calls\":[{}]")), KEY).isEmpty());
            assertTrue(transport.parse(CHAT, bytes(chat.replace("\"content\":\"final\"", "\"content\":\"first\",\"content\":\"final\"")), KEY).isEmpty());
            assertTrue(transport.parse(CHAT, bytes(chat + "{}"), KEY).isEmpty());
            assertTrue(transport.parse(CHAT, bytes(chat.replace("final", KEY)), KEY).isEmpty());
            assertTrue(transport.parse(CHAT, bytes(chat.replace("final", " ")), KEY).isEmpty());
            assertTrue(transport.parse(CHAT, bytes(chat.replace("\"final\"", "42")), KEY).isEmpty());
            assertTrue(transport.parse(CHAT, bytes(chat.replace("\"choices\"", "\"error\":{},\"choices\"")), KEY).isEmpty());

            String message = """
                {"type":"message","role":"assistant","stop_reason":"end_turn","content":[{"type":"text","text":"one"},{"type":"text","text":"two"}]}
                """;
            assertEquals("onetwo", transport.parse(MESSAGES, bytes(message), KEY).orElseThrow());
            assertTrue(transport.parse(MESSAGES, bytes(message.replace("end_turn", "max_tokens")), KEY).isEmpty());
            assertTrue(transport.parse(MESSAGES, bytes(message.replace("\"type\":\"text\"", "\"type\":\"tool_use\"")), KEY).isEmpty());
            assertTrue(transport.parse(MESSAGES, bytes(message.replace("one", "fixture-").replace("two", "secret")), KEY).isEmpty());
            assertTrue(transport.parse(MESSAGES, bytes(message.replace("one", "fixture\\u002dsecret")), KEY).isEmpty());
        }
    }

    @Test
    void keepsAnthropicFinalTextInOrderAndIgnoresRecognizedReasoning() {
        try (var transport = new ByokTransport(json)) {
            String message = """
                {"type":"message","role":"assistant","stop_reason":"end_turn","content":[
                  {"type":"thinking","thinking":"private first thought","signature":"fixture-signature"},
                  {"type":"text","text":"one"},
                  {"type":"redacted_thinking","data":"fixture-ciphertext"},
                  {"type":"text","text":"two"}
                ]}
                """;
            assertEquals("onetwo", transport.parse(MESSAGES, bytes(message), KEY).orElseThrow());
            String reasoningOnly = """
                {"type":"message","role":"assistant","stop_reason":"end_turn","content":[
                  {"type":"thinking","thinking":"private first thought","signature":"fixture-signature"},
                  {"type":"redacted_thinking","data":"fixture-ciphertext"}
                ]}
                """;
            assertTrue(transport.parse(MESSAGES, bytes(reasoningOnly), KEY).isEmpty());
            assertTrue(transport.parse(MESSAGES, bytes(message.replace("end_turn", "refusal")), KEY).isEmpty());
            assertTrue(transport.parse(MESSAGES, bytes(message.replace("end_turn", "max_tokens")), KEY).isEmpty());
            assertTrue(transport.parse(MESSAGES, bytes(message.replace("redacted_thinking", "tool_use")), KEY).isEmpty());
            assertTrue(transport.parse(MESSAGES, bytes(message.replace("redacted_thinking", "unknown_type")), KEY).isEmpty());
            assertTrue(transport.parse(MESSAGES, bytes(message.replace("private first thought", KEY)), KEY).isEmpty());
        }
    }
    @Test
    void rejectsRedirectsAndOversizedResponsesBeforeParsing() {
        var redirect = new BasicClassicHttpResponse(302);
        redirect.setHeader("Location", "https://other.example.com/v1/messages");
        assertThrows(IOException.class, () -> ByokTransport.readResponse(redirect));
        var oversized = new BasicClassicHttpResponse(200);
        oversized.setEntity(new ByteArrayEntity(new byte[ByokTransport.MAX_RESPONSE_BYTES + 1], ContentType.APPLICATION_JSON));
        assertThrows(IOException.class, () -> ByokTransport.readResponse(oversized));
        oversized.setEntity(new InputStreamEntity(new ByteArrayInputStream(new byte[ByokTransport.MAX_RESPONSE_BYTES + 1]),
            ContentType.APPLICATION_JSON));
        assertThrows(IOException.class, () -> ByokTransport.readResponse(oversized));
    }

    @Test
    void socketUsesTheSameCheckedAddressWithoutAnyNetworkConnectionInThisTest() throws Exception {
        InetAddress vettedAddress = InetAddress.getByName("1.1.1.1");
        var lookups = new AtomicInteger();
        var connectedTo = new AtomicReference<SocketAddress>();
        var resolver = new ByokEndpoint.PublicDnsResolver(host -> {
            lookups.incrementAndGet();
            return new InetAddress[] {vettedAddress};
        });
        try (var client = ByokTransport.newClient(resolver, proxy -> new Socket(Proxy.NO_PROXY) {
            @Override
            public void connect(SocketAddress endpoint, int timeout) throws IOException {
                connectedTo.set(endpoint);
                throw new ConnectException("fixture ends before network I/O");
            }
        })) {
            var request = new HttpPost("https://gateway.example.com/v1/chat/completions");
            assertThrows(IOException.class, () -> client.execute(request, ByokTransport::readResponse));
        }
        assertEquals(1, lookups.get());
        assertEquals(new InetSocketAddress(vettedAddress, 443), connectedTo.get());
    }

    @Test
    void providerDeadlineCancelsTheRequestAndReturnsWithoutWaitingForTheWorker() throws Exception {
        try (var transport = new ByokTransport(json)) {
            var request = new HttpPost("https://gateway.example.com/v1/messages");
            long start = System.nanoTime();
            var result = transport.withDeadline(request, () -> {
                Thread.sleep(10_000);
                return bytes("{}");
            }, Duration.ofMillis(30));
            assertTrue(result.isEmpty());
            assertTrue(request.isCancelled());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(2)) < 0);
        }
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
