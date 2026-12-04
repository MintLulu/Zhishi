package cn.zhishi.ai;

import static cn.zhishi.ai.ByokEndpoint.OPENAI_CHAT_COMPLETIONS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import cn.zhishi.common.Store;
import cn.zhishi.core.Api.Problem;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class AiProviderServiceTest {
    private static final String OWNER = "fixture-student";
    private static final String ENDPOINT = "https://gateway.example.com/v1/chat/completions";
    private static final String MODEL = "fixture-model";
    private static final String KEY = "fixture-Key-Secret";
    private final Store db = mock(Store.class);
    private final ProviderKeyCipher cipher = new ProviderKeyCipher(Base64.getEncoder().encodeToString(new byte[32]));
    private final AiProviderService service = new AiProviderService(db, cipher, mock(ByokTransport.class));

    @Test
    void rejectsSubmittedKeyInEndpointPathHostOrModelWithoutWriting() {
        assertAll(
            () -> rejects(withKey("https://gateway.example.com/" + KEY + "/v1/chat/completions", MODEL)),
            () -> rejects(withKey("https://fixture-key-secret.example.com/v1/chat/completions", MODEL)),
            () -> rejects(withKey(ENDPOINT, "namespace/" + KEY)));
        verify(db, never()).run(anyString(), any(Object[].class));
    }

    @Test
    void rejectsRetainedKeyInAModelChangeWithoutWriting() {
        byte[] encrypted = cipher.encrypt(KEY, String.join("\n", OWNER, OPENAI_CHAT_COMPLETIONS, ENDPOINT, MODEL));
        when(db.find(contains("FROM student_ai_settings"), eq(OWNER))).thenReturn(Optional.of(Map.of(
            "protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT, "model", MODEL, "key_ciphertext", encrypted)));

        rejects(Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT, "model", "namespace/" + KEY));

        verify(db, never()).run(anyString(), any(Object[].class));
    }

    @Test
    void rejectsPercentEncodedEndpointPathsBeforeAccessingStorage() {
        rejects(withKey("https://gateway.example.com/fixture%2DKey%2DSecret/v1/chat/completions", MODEL));
        verifyNoInteractions(db);
    }

    private void rejects(Map<String, Object> input) {
        var failure = assertThrows(Problem.class, () -> service.save(OWNER, input));
        assertEquals(400, failure.status);
        assertFalse(failure.getMessage().contains(KEY));
    }

    private static Map<String, Object> withKey(String endpoint, String model) {
        return Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", endpoint, "model", model, "apiKey", KEY);
    }
}
