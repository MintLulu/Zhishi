package cn.zhishi.ai;

import cn.zhishi.common.Store;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

class AiMasterKeyTest {
    @TempDir Path directory;
    private static final String ORIGINAL = testMaster((byte) 1);
    private static final String OTHER = testMaster((byte) 2);
    private static final String BINDING = "student\nOPENAI_CHAT_COMPLETIONS\nhttps://api.example.com/v1/chat/completions\nfixture";
    private final Registry registry = new Registry();
    private final TransactionTemplate tx = new TransactionTemplate(new FixtureTransactions());

    @Test
    void unconfiguredSingleNodeBootstrapsAndReusesKeyAcrossStarts() throws Exception {
        Path keyFile = directory.resolve("master.key");
        var first = resolve("", keyFile);
        assertTrue(first.ready());
        assertTrue(Files.isRegularFile(keyFile));
        if (Files.getFileStore(directory).supportsFileAttributeView("posix")) {
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(keyFile));
        }
        var ciphertext = first.encrypt("synthetic-byok-key", BINDING);
        assertEquals("synthetic-byok-key", resolve("", keyFile).decrypt(ciphertext, BINDING).orElseThrow());
        assertEquals(1, registry.binds);
    }

    @Test
    void failedDatabaseRegistrationCanReusePublishedFile() throws Exception {
        Path keyFile = directory.resolve("master.key");
        registry.rejectRegistration = true;
        assertFalse(resolve("", keyFile).ready());
        assertTrue(Files.isRegularFile(keyFile));
        var published = ProviderKeyCipher.decodeMaster(Files.readString(keyFile));
        assertNotNull(published);
        var ciphertext = new ProviderKeyCipher(published).encrypt("synthetic-byok-key", BINDING);
        registry.rejectRegistration = false;
        var recovered = resolve("", keyFile);
        assertEquals("synthetic-byok-key", recovered.decrypt(ciphertext, BINDING).orElseThrow());
        assertEquals(1, registry.binds);
    }

    @Test
    void explicitKeyWinsWithoutWritingFileAndMismatchNeverFallsBack() throws Exception {
        Path keyFile = directory.resolve("master.key");
        var explicit = resolve(ORIGINAL, keyFile);
        assertTrue(explicit.ready());
        assertFalse(Files.exists(keyFile));
        var ciphertext = explicit.encrypt("synthetic-byok-key", BINDING);

        writeFile(keyFile, ORIGINAL);
        assertFalse(resolve(OTHER, keyFile).ready());
        assertFalse(resolve("   ", keyFile).ready());
        assertFalse(resolve("invalid-base64", keyFile).ready());
        assertEquals("synthetic-byok-key", resolve("", keyFile).decrypt(ciphertext, BINDING).orElseThrow());
        assertEquals(1, registry.binds);
    }

    @Test
    void registeredKeyLossNeverGeneratesEvenWithoutSettings() throws Exception {
        Path keyFile = directory.resolve("master.key");
        assertTrue(resolve("", keyFile).ready());
        Files.delete(keyFile);
        assertFalse(resolve("", keyFile).ready());
        assertFalse(Files.exists(keyFile));
        assertEquals(1, registry.binds);
    }

    @Test
    void corruptedMasterFileIsNeverReplaced() throws Exception {
        Path keyFile = directory.resolve("master.key");
        writeFile(keyFile, "corrupted");
        assertFalse(resolve("", keyFile).ready());
        assertEquals("corrupted", Files.readString(keyFile));
        assertEquals(0, registry.binds);
    }

    @Test
    void existingStudentAndDisabledClassCiphertextsRequireOriginalKey() throws Exception {
        Path keyFile = directory.resolve("master.key");
        var cipher = new ProviderKeyCipher(ORIGINAL);
        String classBinding = "CLASS:class\nteacher\nANTHROPIC_MESSAGES\nhttps://api.example.com/v1/messages\nfixture";
        String challengeBinding = "ai-settings-transport-v1\nstudent\nUSER:student\nchallenge";
        registry.encrypted = List.of(
            legacy(true, BINDING, cipher.encrypt("legacy-student", BINDING)),
            legacy(true, classBinding, cipher.encrypt("legacy-class", classBinding)),
            legacy(false, challengeBinding, cipher.encrypt("legacy-transport", challengeBinding))
        );
        assertFalse(resolve("", keyFile).ready());
        assertFalse(Files.exists(keyFile));
        assertFalse(resolve(OTHER, keyFile).ready());
        assertEquals(0, registry.binds);
        var recovered = resolve(ORIGINAL, keyFile);
        assertTrue(recovered.ready());
        assertFalse(Files.exists(keyFile));
        assertEquals("legacy-class", recovered.decrypt((byte[]) registry.encrypted.get(1).get("encrypted"),
            classBinding).orElseThrow());
        assertEquals(1, registry.binds);
    }

    @Test
    void oneDamagedPersistentEntryDoesNotPreventReclaimingTheOriginalKey() {
        Path file = directory.resolve("master.key");
        var original = new ProviderKeyCipher(ORIGINAL);
        byte[] good = original.encrypt("legacy-student", BINDING);
        byte[] bad = good.clone();
        bad[bad.length - 1] ^= 1;
        byte[] unchanged = bad.clone();
        registry.encrypted = List.of(legacy(true, BINDING, bad), legacy(true, BINDING, good));

        var resumed = resolve(ORIGINAL, file);

        assertTrue(resumed.ready());
        assertEquals("legacy-student", resumed.decrypt(good, BINDING).orElseThrow());
        assertArrayEquals(unchanged, bad);
        assertEquals(1, registry.binds);
    }

    @Test
    void onlyMatchingTransportCannotClaimWhenAllPersistentRecordsMismatch() {
        Path file = directory.resolve("master.key");
        var original = new ProviderKeyCipher(ORIGINAL);
        var other = new ProviderKeyCipher(OTHER);
        registry.encrypted = List.of(
            legacy(true, BINDING, original.encrypt("legacy-student", BINDING)),
            legacy(false, BINDING, other.encrypt("temporary-challenge", BINDING))
        );

        assertFalse(resolve(OTHER, file).ready());
        assertFalse(Files.exists(file));
        assertEquals(0, registry.binds);
    }

    @Test
    void aDamagedTransportDoesNotPreventReclaimingWithAMatchingPersistentRecord() {
        Path file = directory.resolve("master.key");
        var original = new ProviderKeyCipher(ORIGINAL);
        registry.encrypted = List.of(
            legacy(false, BINDING, new byte[45]),
            legacy(true, BINDING, original.encrypt("legacy-student", BINDING))
        );

        assertTrue(resolve(ORIGINAL, file).ready());
        assertEquals(1, registry.binds);
    }

    @Test
    void onlyLegacyTransportCanAuthenticateAKeyWhenThereAreNoPersistentRecords() {
        Path file = directory.resolve("master.key");
        var original = new ProviderKeyCipher(ORIGINAL);
        registry.encrypted = List.of(
            legacy(false, BINDING, new byte[45]),
            legacy(false, BINDING, original.encrypt("temporary-challenge", BINDING))
        );

        assertFalse(resolve("", file).ready());
        assertFalse(Files.exists(file));
        assertTrue(resolve(ORIGINAL, file).ready());
        assertEquals(1, registry.binds);
    }

    private static Map<String, Object> legacy(boolean persistent, String binding, byte[] encrypted) {
        return Map.of("source_kind", persistent ? "setting" : "transport", "binding", binding, "encrypted", encrypted);
    }

    private ProviderKeyCipher resolve(String explicit, Path file) {
        return new ProviderKeyCipher(new AiMasterKey(registry, tx).resolve(explicit, file.toString()));
    }

    private static void writeFile(Path file, String value) throws Exception {
        Files.writeString(file, value);
        if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        }
    }

    private static String testMaster(byte seed) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, seed);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static final class Registry extends Store {
        private byte[] fingerprint;
        private int binds;
        private boolean rejectRegistration;
        private List<Map<String, Object>> encrypted = List.of();

        Registry() { super(null, null); }

        @Override
        public List<Map<String, Object>> list(String sql, Object... args) {
            if (sql.contains("FOR UPDATE")) {
                var row = new LinkedHashMap<String, Object>();
                row.put("fingerprint", fingerprint);
                return List.of(row);
            }
            assertTrue(sql.contains("FROM student_ai_settings"));
            assertTrue(sql.contains("FROM class_ai_settings"));
            assertTrue(sql.contains("FROM ai_settings_transport"));
            assertTrue(sql.contains("expires_at"));
            return encrypted;
        }

        @Override
        public int run(String sql, Object... args) {
            if (rejectRegistration) return 0;
            assertNull(fingerprint);
            assertEquals(1, args.length);
            fingerprint = ((byte[]) args[0]).clone();
            assertEquals(32, fingerprint.length);
            binds++;
            return 1;
        }
    }

    private static final class FixtureTransactions extends AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object context, TransactionDefinition definition) {}
        @Override protected void doCommit(DefaultTransactionStatus status) {}
        @Override protected void doRollback(DefaultTransactionStatus status) {}
    }
}
