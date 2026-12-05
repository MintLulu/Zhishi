package cn.zhishi.ai;

import cn.zhishi.common.Store;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.support.TransactionTemplate;

final class AiMasterKey {
    private static final Logger log = LoggerFactory.getLogger(AiMasterKey.class);
    private static final String LEGACY_KEYS = """
        SELECT CAST(CONCAT_WS(CHAR(10), user_id, protocol, endpoint, model) AS CHAR CHARACTER SET utf8mb4) AS binding,
            key_ciphertext AS encrypted, 'setting' AS source_kind FROM student_ai_settings
        UNION ALL
        SELECT CAST(CONCAT_WS(CHAR(10), CONCAT('CLASS:', class_id), provider_user_id, protocol, endpoint, model)
            AS CHAR CHARACTER SET utf8mb4), key_ciphertext, 'setting' FROM class_ai_settings
        UNION ALL
        SELECT CAST(CONCAT_WS(CHAR(10), 'ai-settings-transport-v1', actor_id, target, kid) AS CHAR CHARACTER SET utf8mb4),
            private_ciphertext, 'transport' FROM ai_settings_transport WHERE expires_at>CURRENT_TIMESTAMP(3)
        """;
    private final Store db;
    private final TransactionTemplate tx;

    AiMasterKey(Store db, TransactionTemplate tx) {
        this.db = db;
        this.tx = tx;
    }

    SecretKeySpec resolve(String explicit, String keyFile) {
        if (explicit.isEmpty() && keyFile.isBlank()) return unavailable("no key source configured");
        try {
            return tx.execute(status -> {
                try {
                    return resolveLocked(explicit, keyFile);
                } catch (IOException | IllegalArgumentException | UnsupportedOperationException failure) {
                    return unavailable("key file cannot be read or initialized safely");
                }
            });
        } catch (DataAccessException failure) {
            return unavailable("key binding database operation failed");
        }
    }

    private SecretKeySpec resolveLocked(String explicit, String keyFile) throws IOException {
        var registry = db.find("SELECT fingerprint FROM ai_byok_master_binding WHERE id=1 FOR UPDATE");
        if (registry.isEmpty()) return unavailable("key binding record is missing");
        byte[] registered = (byte[]) registry.get().get("fingerprint");

        Path file = null;
        SecretKeySpec candidate;
        if (!explicit.isEmpty()) {
            candidate = ProviderKeyCipher.decodeMaster(explicit);
            if (candidate == null) return unavailable("explicit key has an invalid format");
        } else {
            file = Path.of(keyFile).toAbsolutePath().normalize();
            candidate = readFile(file);
        }

        if (registered != null) {
            if (candidate == null || !MessageDigest.isEqual(registered, fingerprint(candidate))) {
                return unavailable("the original registered key is missing or mismatched");
            }
            return candidate;
        }

        var legacy = db.list(LEGACY_KEYS);
        if (candidate == null) {
            if (!legacy.isEmpty()) return unavailable("existing encrypted settings require the original key");
            candidate = createFile(file);
        } else if (!legacy.isEmpty()) {
            var cipher = new ProviderKeyCipher(candidate);
            // A valid saved credential establishes the original key even if another row is damaged.
            // Only use a short-lived transport challenge when no saved credentials exist yet.
            var settings = legacy.stream().filter(row -> "setting".equals(row.get("source_kind"))).toList();
            var evidence = settings.isEmpty() ? legacy : settings;
            if (evidence.stream().noneMatch(row ->
                    cipher.authenticates((byte[]) row.get("encrypted"), (String) row.get("binding")))) {
                return unavailable("existing encrypted settings require a matching original key");
            }
        }

        if (db.run("UPDATE ai_byok_master_binding SET fingerprint=? WHERE id=1 AND fingerprint IS NULL",
                fingerprint(candidate)) != 1) {
            return unavailable("key binding could not be recorded");
        }
        return candidate;
    }

    private static SecretKeySpec readFile(Path file) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException absent) {
            return null;
        }
        if (!attributes.isRegularFile()) throw new IOException();
        if (Files.getFileStore(file).supportsFileAttributeView("posix")
                && !PosixFilePermissions.fromString("rw-------").containsAll(
                    Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException();
        }
        try (var stream = Files.newInputStream(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            byte[] encoded = stream.readNBytes(129);
            try {
                if (encoded.length > 128) throw new IOException();
                var key = ProviderKeyCipher.decodeMaster(new String(encoded, StandardCharsets.US_ASCII));
                if (key == null) throw new IOException();
                return key;
            } finally {
                Arrays.fill(encoded, (byte) 0);
            }
        }
    }

    private static SecretKeySpec createFile(Path file) throws IOException {
        Path parent = file.getParent();
        if (parent == null || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
        boolean posix = Files.getFileStore(parent).supportsFileAttributeView("posix");
        Path temporary = posix
            ? Files.createTempFile(parent, ".byok-", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            : Files.createTempFile(parent, ".byok-", ".tmp");

        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        byte[] encoded = Base64.getEncoder().encode(raw);
        try {
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                var data = ByteBuffer.wrap(encoded);
                while (data.hasRemaining()) channel.write(data);
                channel.force(true);
            }
            try {
                // Publishing a complete inode cannot truncate a key another process already installed.
                Files.createLink(file, temporary);
            } catch (FileAlreadyExistsException concurrentPublish) {
                var existing = readFile(file);
                if (existing == null) throw new IOException();
                return existing;
            }
            if (posix) {
                try (var directory = FileChannel.open(parent, StandardOpenOption.READ)) {
                    directory.force(true);
                }
            }
            return new SecretKeySpec(raw, "AES");
        } finally {
            Arrays.fill(raw, (byte) 0);
            Arrays.fill(encoded, (byte) 0);
            Files.deleteIfExists(temporary);
        }
    }

    private static byte[] fingerprint(SecretKeySpec key) {
        byte[] raw = key.getEncoded();
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update("zhishi:ai-byok-master:v1\n".getBytes(StandardCharsets.US_ASCII));
            return digest.digest(raw);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    private static SecretKeySpec unavailable(String reason) {
        log.warn("AI credential storage unavailable: {}", reason);
        return null;
    }
}
