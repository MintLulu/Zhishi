package cn.zhishi.ai;

import cn.zhishi.common.Store;
import java.net.URI;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.mockito.MockMakers;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ClassAiProviderServiceTest {
    private static final String OPENAI = "OPENAI_CHAT_COMPLETIONS";
    private static final String ENDPOINT = "https://api.openai.com/v1/chat/completions";
    private static final String STUDENT = "student-a";
    private static final String CLASS = "class-a";
    private static final String PROVIDER = "teacher-a";
    private static final String RECORD = "recitation-a";
    private static final String GENERATION = "class-config-a";
    private static final String KEY = "synthetic-key-opaque";
    private final Store db = mock(Store.class, withSettings().mockMaker(MockMakers.SUBCLASS));
    private final ByokTransport transport = mock(ByokTransport.class, withSettings().mockMaker(MockMakers.SUBCLASS));
    private final ProviderKeyCipher cipher = new ProviderKeyCipher(Base64.getEncoder().encodeToString(new byte[32]));
    private final ClassAiProviderService classes = new ClassAiProviderService(db, cipher, transport, null,
        new ClassAiDailyUsage(db,"Asia/Shanghai"));

    @Test
    void consentIsBoundToActiveConfigurationStudentAndConcreteRecitation() {
        String grant = classes.consent(STUDENT, RECORD, GENERATION);
        assertTrue(classes.matchesConsent(STUDENT, RECORD, GENERATION, grant));
        assertFalse(classes.matchesConsent(STUDENT, RECORD, "class-config-b", grant));
        assertFalse(classes.matchesConsent("student-b", RECORD, GENERATION, grant));
        assertFalse(classes.matchesConsent(STUDENT, "recitation-b", GENERATION, grant));
        String tampered = (grant.startsWith("a") ? "b" : "a") + grant.substring(1);
        assertFalse(classes.matchesConsent(STUDENT, RECORD, GENERATION, tampered));

        var expired = Base64.getUrlEncoder().withoutPadding().encodeToString(cipher.encrypt(
            GENERATION + "\n" + Instant.now().minusSeconds(1).getEpochSecond(),
            String.join("\n", "class-ai-consent", STUDENT, RECORD)));
        assertFalse(classes.matchesConsent(STUDENT, RECORD, GENERATION, expired));
    }

    @Test
    void savedAndEnabledClassSettingsRemainUnusableWithoutDifyConfiguration() {
        var connection = new AiProviderConnection(OPENAI, URI.create(ENDPOINT), "fake-model");
        var stored = Map.<String,Object>of(
            "provider_user_id", PROVIDER, "protocol", OPENAI, "endpoint", ENDPOINT, "model", connection.model(),
            "key_ciphertext", cipher.encrypt(KEY, connection.binding("CLASS:" + CLASS + "\n" + PROVIDER)),
            "enabled", true, "generation", GENERATION);
        when(db.find(contains("SELECT c.id FROM"), eq(PROVIDER), eq(CLASS))).thenReturn(Optional.of(Map.of("id", CLASS)));
        when(db.find(contains("SELECT p.provider_user_id"), eq(CLASS))).thenReturn(Optional.of(stored));

        var missingWorkflow = classes.settings(PROVIDER, CLASS, false);
        assertEquals(false, missingWorkflow.get("workflowReady"));
        assertEquals(true, missingWorkflow.get("configured"));
        assertEquals(true, missingWorkflow.get("enabled"));
        assertEquals(false, missingWorkflow.get("usable"));
        assertEquals(true, classes.settings(PROVIDER, CLASS, true).get("usable"));
    }

    @Test
    void rechecksClassEligibilityInTheModelTransportBeforeItCanSend() {
        String model = "fake-model";
        var connection = new AiProviderConnection(OPENAI, URI.create(ENDPOINT), model);
        var stored = Map.<String,Object>of(
            "provider_user_id", PROVIDER, "protocol", OPENAI, "endpoint", ENDPOINT, "model", model,
            "key_ciphertext", cipher.encrypt(KEY, connection.binding("CLASS:" + CLASS + "\n" + PROVIDER)),
            "enabled", true, "generation", GENERATION);
        when(db.find(contains("c.student_api_enabled=TRUE"), eq(CLASS), eq(STUDENT)))
            .thenReturn(Optional.of(stored), Optional.empty());
        var sent = new AtomicBoolean(false);
        when(transport.completeIfAuthorized(eq(OPENAI), eq(URI.create(ENDPOINT)), eq(model), eq(KEY),
                eq("system"), eq("task"), eq(100), any())).thenAnswer(call -> {
            var stillAuthorized = call.getArgument(7, BooleanSupplier.class);
            sent.set(stillAuthorized.getAsBoolean());
            return Optional.empty();
        });

        assertTrue(classes.complete(STUDENT, CLASS, GENERATION, "system", "task", 100).isEmpty());
        assertFalse(sent.get());
        verify(db, times(2)).find(contains("c.student_api_enabled=TRUE"), eq(CLASS), eq(STUDENT));
        verify(transport).completeIfAuthorized(eq(OPENAI), eq(URI.create(ENDPOINT)), eq(model), eq(KEY),
            eq("system"), eq("task"), eq(100), any());
    }
}
