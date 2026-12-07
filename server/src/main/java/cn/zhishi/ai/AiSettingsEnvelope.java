package cn.zhishi.ai;

import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
class AiSettingsEnvelope {
    private static final int RSA_BYTES = 256;
    private static final int MAX_JSON_BYTES = 8192;
    private static final int MAX_ENVELOPE_CHARS = 12000;
    private static final Set<String> HEADER_FIELDS = Set.of("alg", "enc", "kid");
    private static final OAEPParameterSpec OAEP = new OAEPParameterSpec(
        "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);
    private static final TypeReference<Map<String,Object>> OBJECT = new TypeReference<>() {};
    private final Store db;
    private final ProviderKeyCipher storage;
    private final ObjectReader strict;

    AiSettingsEnvelope(Store db, ProviderKeyCipher storage, ObjectMapper json) {
        this.db = db;
        this.storage = storage;
        this.strict = json.readerFor(OBJECT).with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    // Callers authorize and lock the configuration's owner or class for the whole transaction.
    Map<String,String> issue(String actor, String target) {
        requireStorage();
        String kid = UUID.randomUUID().toString();
        KeyPair pair = generate();
        byte[] privateKey = pair.getPrivate().getEncoded();
        try {
            db.run("""
                INSERT INTO ai_settings_transport(actor_id,target,kid,private_ciphertext,expires_at)
                VALUES(?,?,?,?,CURRENT_TIMESTAMP(3)+INTERVAL 120 SECOND) AS incoming
                ON DUPLICATE KEY UPDATE kid=incoming.kid,private_ciphertext=incoming.private_ciphertext,
                    expires_at=incoming.expires_at
                """, actor, target, kid, storage.encrypt(encode(privateKey), binding(actor, target, kid)));
        } finally {
            Arrays.fill(privateKey, (byte) 0);
        }
        var publicKey = (RSAPublicKey) pair.getPublic();
        return Map.of("kid", kid, "n", encodeUnsigned(publicKey.getModulus()),
            "e", encodeUnsigned(publicKey.getPublicExponent()));
    }

    Map<String,Object> open(String actor, String target, byte[] wrapper) {
        requireStorage();
        try {
            if (wrapper.length > MAX_ENVELOPE_CHARS + 128) throw invalid();
            var input = readObject(wrapper);
            if (input.size() != 1 || !(input.get("envelope") instanceof String value)
                    || value.length() > MAX_ENVELOPE_CHARS) throw invalid();
            String[] parts = value.split("\\.", -1);
            if (parts.length != 5) throw invalid();
            var header = readObject(segment(parts[0], 1, 180));
            if (!header.keySet().equals(HEADER_FIELDS) || !"RSA-OAEP-256".equals(header.get("alg"))
                    || !"A256GCM".equals(header.get("enc")) || !(header.get("kid") instanceof String kid)
                    || !kid.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) throw invalid();
            byte[] wrappedKey = segment(parts[1], RSA_BYTES, RSA_BYTES);
            byte[] iv = segment(parts[2], 12, 12);
            byte[] ciphertext = segment(parts[3], 1, MAX_JSON_BYTES);
            byte[] tag = segment(parts[4], 16, 16);
            var row = db.find("""
                SELECT private_ciphertext AS encrypted FROM ai_settings_transport
                WHERE actor_id=? AND target=? AND kid=? AND expires_at>CURRENT_TIMESTAMP(3) FOR UPDATE
                """, actor, target, kid).orElseThrow(AiSettingsEnvelope::expired);
            String encoded = storage.decrypt((byte[]) row.get("encrypted"), binding(actor, target, kid))
                .orElseThrow(AiSettingsEnvelope::expired);
            return decrypt(encoded, parts[0], wrappedKey, iv, ciphertext, tag);
        } catch (GeneralSecurityException | IOException | IllegalArgumentException ignored) {
            throw invalid();
        }
    }

    void invalidate(String target) {
        db.run("DELETE FROM ai_settings_transport WHERE target=?", target);
    }

    private Map<String,Object> decrypt(String encoded, String aad, byte[] wrappedKey, byte[] iv,
                                       byte[] ciphertext, byte[] tag) throws GeneralSecurityException, IOException {
        byte[] privateKey = Base64.getUrlDecoder().decode(encoded);
        try {
            var rsa = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
            rsa.init(Cipher.DECRYPT_MODE, KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(privateKey)), OAEP);
            byte[] aesKey = rsa.doFinal(wrappedKey);
            try {
                if (aesKey.length != 32) throw invalid();
                var aes = Cipher.getInstance("AES/GCM/NoPadding");
                aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new GCMParameterSpec(128, iv));
                aes.updateAAD(aad.getBytes(StandardCharsets.US_ASCII));
                byte[] plaintext = aes.doFinal(ByteBuffer.allocate(ciphertext.length + tag.length).put(ciphertext).put(tag).array());
                try {
                    return readObject(plaintext);
                } finally {
                    Arrays.fill(plaintext, (byte) 0);
                }
            } finally {
                Arrays.fill(aesKey, (byte) 0);
            }
        } finally {
            Arrays.fill(privateKey, (byte) 0);
        }
    }

    private Map<String,Object> readObject(byte[] bytes) throws IOException {
        String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        Map<String,Object> object = strict.readValue(json);
        if (object == null) throw invalid();
        return object;
    }

    private static KeyPair generate() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(8 * RSA_BYTES);
            return generator.generateKeyPair();
        } catch (GeneralSecurityException ignored) {
            throw new IllegalStateException("AI 设置加密不可用");
        }
    }

    private void requireStorage() {
        if (!storage.ready()) throw new ApiProblem(503, "AI_KEY_STORAGE_UNAVAILABLE", "服务端尚不能保存 AI 密钥");
    }

    private static byte[] segment(String part, int min, int max) {
        if (part.length() > (max * 4 + 2) / 3 || !part.matches("[A-Za-z0-9_-]+")) throw invalid();
        byte[] decoded = Base64.getUrlDecoder().decode(part);
        if (decoded.length < min || decoded.length > max || !encode(decoded).equals(part)) throw invalid();
        return decoded;
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String encodeUnsigned(BigInteger number) {
        byte[] bytes = number.toByteArray();
        return encode(bytes[0] == 0 ? Arrays.copyOfRange(bytes, 1, bytes.length) : bytes);
    }

    private static String binding(String actor, String target, String kid) {
        return String.join("\n", "ai-settings-transport-v1", actor, target, kid);
    }

    private static ApiProblem expired() {
        return new ApiProblem(409, "AI_SETTINGS_TRANSPORT_EXPIRED", "保存准备已失效，请再次保存");
    }

    private static ApiProblem invalid() {
        return new ApiProblem(400, "AI_SETTINGS_ENVELOPE_INVALID", "无法验证此 AI 设置，请再次保存");
    }
}
