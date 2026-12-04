package cn.zhishi.ai;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class ProviderKeyCipher {
    private static final int NONCE_LENGTH=12;
    private static final int TAG_LENGTH=128;
    private final SecureRandom random=new SecureRandom();
    private final SecretKeySpec masterKey;

    ProviderKeyCipher(@Value("${app.ai-byok-master-key:}") String master) {
        masterKey=decodeMaster(master);
    }

    boolean ready() {
        return masterKey!=null;
    }

    byte[] encrypt(String key, String binding) {
        byte[] nonce=new byte[NONCE_LENGTH];
        random.nextBytes(nonce);
        byte[] plaintext=key.getBytes(StandardCharsets.US_ASCII);
        try {
            var cipher=init(Cipher.ENCRYPT_MODE,nonce,binding);
            byte[] encrypted=cipher.doFinal(plaintext);
            return ByteBuffer.allocate(nonce.length+encrypted.length).put(nonce).put(encrypted).array();
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("AI 密钥无法加密");
        } finally {
            Arrays.fill(plaintext,(byte)0);
        }
    }

    Optional<String> decrypt(byte[] stored, String binding) {
        if (!ready() || stored.length<=NONCE_LENGTH+TAG_LENGTH/8) return Optional.empty();
        try {
            var cipher=init(Cipher.DECRYPT_MODE,Arrays.copyOf(stored,NONCE_LENGTH),binding);
            byte[] plaintext=cipher.doFinal(stored,NONCE_LENGTH,stored.length-NONCE_LENGTH);
            try {
                return Optional.of(new String(plaintext,StandardCharsets.US_ASCII));
            } finally {
                Arrays.fill(plaintext,(byte)0);
            }
        } catch (GeneralSecurityException ignored) {
            return Optional.empty();
        }
    }

    private Cipher init(int mode, byte[] nonce, String binding) throws GeneralSecurityException {
        var cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode,masterKey,new GCMParameterSpec(TAG_LENGTH,nonce));
        cipher.updateAAD(binding.getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    private static SecretKeySpec decodeMaster(String value) {
        try {
            byte[] bytes=Base64.getDecoder().decode(value.strip());
            try {
                return bytes.length==32 ? new SecretKeySpec(bytes,"AES") : null;
            } finally {
                Arrays.fill(bytes,(byte)0);
            }
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
