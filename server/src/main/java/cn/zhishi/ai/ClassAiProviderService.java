package cn.zhishi.ai;

import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.net.URI;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static cn.zhishi.core.Api.bad;

@Service
class ClassAiProviderService {
    private static final Set<String> SAVE_FIELDS = Set.of("protocol", "endpoint", "model", "apiKey", "enabled");
    private static final String PROVIDER_AUTHORIZED = """
        provider.status='ACTIVE' AND (
            provider.role='SUPER_ADMIN' OR (provider.role='ADMIN' AND EXISTS (
                SELECT 1 FROM admin_class ac WHERE ac.class_id=c.id AND ac.admin_id=provider.id
            )) OR (provider.role='TEACHER' AND EXISTS (
                SELECT 1 FROM class_membership teacher WHERE teacher.class_id=c.id
                    AND teacher.user_id=provider.id AND teacher.state='ACTIVE'
            ))
        )
        """;
    private static final String CONFIGURATION = """
        SELECT p.provider_user_id, p.protocol, p.endpoint, p.model,
               IF(p.grant_valid,p.key_ciphertext,NULL) AS key_ciphertext,
               p.enabled AND p.grant_valid AS enabled, p.generation
        FROM (SELECT s.*, CASE WHEN s.grant_role='SUPER_ADMIN' OR
                  (s.grant_role='ADMIN' AND s.grant_admin_class_id IS NOT NULL) OR
                  (s.grant_role='TEACHER' AND s.grant_member_id IS NOT NULL) THEN TRUE ELSE FALSE END AS grant_valid
              FROM class_ai_settings s) p JOIN school_class c ON p.class_id=c.id
        JOIN app_user provider ON provider.id=p.provider_user_id
        WHERE c.id=?
        """;
    private final Store db;
    private final ProviderKeyCipher cipher;
    private final ByokTransport transport;
    private final AiSettingsEnvelope envelopes;
    private final ClassAiDailyUsage usage;

    ClassAiProviderService(Store db, ProviderKeyCipher cipher, ByokTransport transport,
                           AiSettingsEnvelope envelopes, ClassAiDailyUsage usage) {
        this.db = db;
        this.cipher = cipher;
        this.transport = transport;
        this.envelopes = envelopes;
        this.usage = usage;
    }

    Map<String,Object> settings(String actor, String classId, boolean workflowReady) {
        requireManager(actor, classId);
        return view(actor, classId, workflowReady);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String,String> issue(String actor, String classId) {
        lockManager(actor,classId);
        return envelopes.issue(actor, target(classId));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String,Object> saveSealed(String actor, String classId, byte[] wrapper, boolean workflowReady) {
        var grant=lockManager(actor,classId);
        return saveLocked(actor,classId,grant,envelopes.open(actor,target(classId),wrapper),workflowReady);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String,Object> save(String actor, String classId, Map<String,Object> input, boolean workflowReady) {
        return saveLocked(actor,classId,lockManager(actor,classId),input,workflowReady);
    }

    private Map<String,Object> saveLocked(String actor, String classId, ManagerGrant grant, Map<String,Object> input, boolean workflowReady) {
        if (!cipher.ready()) throw new ApiProblem(503, "AI_KEY_STORAGE_UNAVAILABLE", "暂时无法保存 AI 配置");
        if (!SAVE_FIELDS.containsAll(input.keySet()) || !(input.get("enabled") instanceof Boolean enabled)) {
            throw bad("请明确选择是否启用班级共享");
        }
        var connection = AiProviderConnection.read(input);
        if (connection.officialProvider().isEmpty()) throw bad("班级只支持官方服务预设");
        String key = AiProviderConnection.submittedKey(input);
        if (key.isEmpty()) {
            key = find(classId).filter(old -> old.providerUserId().equals(actor) && connection.canRetain(old.connection()))
                .flatMap(this::key).orElseThrow(() -> bad("请填写自己的服务密钥"));
        }
        connection.requireSafeMetadata(key);
        var stored = new Stored(classId, actor, connection, null, enabled, UUID.randomUUID().toString());
        db.run("""
            INSERT INTO class_ai_settings(class_id,provider_user_id,protocol,endpoint,model,key_ciphertext,enabled,generation,
                grant_user_id,grant_user_status,grant_role,grant_member_id,grant_member_state,grant_admin_id,grant_admin_class_id)
            VALUES(?,?,?,?,?,?,?,?,?,'ACTIVE',?,?,?,?,?) AS incoming
            ON DUPLICATE KEY UPDATE provider_user_id=incoming.provider_user_id,protocol=incoming.protocol,
                endpoint=incoming.endpoint,model=incoming.model,key_ciphertext=incoming.key_ciphertext,
                enabled=incoming.enabled,generation=incoming.generation,
                grant_user_id=incoming.grant_user_id,grant_user_status=incoming.grant_user_status,
                grant_role=incoming.grant_role,grant_member_id=incoming.grant_member_id,grant_member_state=incoming.grant_member_state,
                grant_admin_id=incoming.grant_admin_id,grant_admin_class_id=incoming.grant_admin_class_id
            """, classId, actor, connection.protocol(), connection.endpoint().toString(), connection.model(),
                cipher.encrypt(key, stored.aad()), enabled, stored.generation(), actor,
                grant.role(), grant.memberId(), grant.memberId()==null?null:"ACTIVE",
                grant.adminClassId()==null?null:actor, grant.adminClassId());
        envelopes.invalidate(target(classId));
        return view(actor, classId, workflowReady);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String,Object> disable(String actor, String classId, boolean workflowReady) {
        lockManager(actor,classId);
        db.run("UPDATE class_ai_settings SET enabled=FALSE,generation=? WHERE class_id=? AND enabled=TRUE",
            UUID.randomUUID().toString(), classId);
        envelopes.invalidate(target(classId));
        return view(actor, classId, workflowReady);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String,Object> delete(String actor, String classId, boolean workflowReady) {
        lockManager(actor,classId);
        db.run("DELETE FROM class_ai_settings WHERE class_id=?", classId);
        envelopes.invalidate(target(classId));
        return view(actor, classId, workflowReady);
    }

    private Map<String,Object> view(String actor, String classId, boolean workflowReady) {
        var stored = find(classId);
        boolean configured = stored.flatMap(this::key).isPresent();
        boolean enabled = stored.map(Stored::enabled).orElse(false);
        var response = new LinkedHashMap<String,Object>();
        response.put("storageReady", cipher.ready());
        response.put("workflowReady", workflowReady);
        response.put("configured", configured);
        response.put("reconfigurationRequired",stored.filter(row -> row.ciphertext()==null).isPresent());
        response.put("enabled", enabled);
        response.put("usable", workflowReady && configured && enabled
            && db.find(CONFIGURATION + " AND c.status='ACTIVE' AND c.student_api_enabled AND " + PROVIDER_AUTHORIZED, classId).isPresent());
        response.put("canRetainKey", configured && stored.orElseThrow().providerUserId().equals(actor));
        response.put("presets", ByokEndpoint.presets());
        stored.ifPresent(row -> {
            response.put("protocol", row.connection().protocol());
            response.put("endpoint", row.connection().endpoint().toString());
            response.put("model", row.connection().model());
        });
        return response;
    }

    Map<String,Object> dailyUsage(String actor, String classId) {
        requireManager(actor,classId);
        return usage.summary(classId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String,Object> setDailyLimit(String actor, String classId, Integer limit) {
        lockManager(actor,classId);
        db.run("UPDATE school_class SET daily_ai_limit=? WHERE id=?", limit, classId);
        return usage.summary(classId);
    }

    Map<String,Object> studentAccess(String actor, String classId) {
        requireManager(actor,classId);
        var row=db.row("SELECT student_api_enabled FROM school_class WHERE id=?",classId);
        return Map.of("studentApiEnabled",Store.bool(row.get("student_api_enabled")));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String,Object> setStudentAccess(String actor, String classId, boolean enabled) {
        lockManager(actor,classId);
        int changed=db.run("UPDATE school_class SET student_api_enabled=? WHERE id=? AND student_api_enabled<>?",
            enabled,classId,enabled);
        if (changed>0) {
            db.run("UPDATE class_ai_settings SET generation=? WHERE class_id=?",UUID.randomUUID().toString(),classId);
        }
        return Map.of("studentApiEnabled",enabled);
    }

    List<Map<String,Object>> studentClasses(String student) {
        return db.list("""
            SELECT c.id,c.name FROM school_class c JOIN class_membership m ON m.class_id=c.id
            WHERE m.user_id=? AND m.state='ACTIVE' AND c.status='ACTIVE' AND c.student_api_enabled
            ORDER BY c.name,c.id
            """,student);
    }

    Map<String,Object> preference(String owner) {
        var result=new LinkedHashMap<String,Object>();
        var row=db.find("""
            SELECT api_source_preference,preferred_api_class_id FROM learner_preferences WHERE owner_id=?
            """,owner).orElse(Map.of());
        result.put("source",row.getOrDefault("api_source_preference","PERSONAL"));
        result.put("classId",row.get("preferred_api_class_id"));
        return result;
    }

    Map<String,Object> preferenceWithEligibility(String owner) {
        var result=preference(owner);
        result.put("eligibleClasses",studentClasses(owner).stream()
            .filter(row -> eligible(owner,(String)row.get("id")).filter(choice -> choice.generation()!=null).isPresent())
            .toList());
        return result;
    }

    @Transactional
    public Map<String,Object> setPreference(String owner, String source, String classId) {
        if (classId!=null && eligible(owner,classId).filter(choice -> choice.generation()!=null).isEmpty()) {
            throw new ApiProblem(403,"CLASS_ACCESS_DENIED","该班级的 AI 来源不可用");
        }
        db.run("""
            INSERT INTO learner_preferences(owner_id,api_source_preference,preferred_api_class_id)
            VALUES(?,?,?) AS incoming ON DUPLICATE KEY UPDATE
              api_source_preference=incoming.api_source_preference,preferred_api_class_id=incoming.preferred_api_class_id
            """,owner,source,classId);
        return preferenceWithEligibility(owner);
    }

    String className(String classId) {
        return (String) db.row("SELECT name FROM school_class WHERE id=?",classId).get("name");
    }

    Optional<ClassChoice> eligible(String student, String classId) {
        return active(student, classId).map(row ->
            new ClassChoice(row.connection().officialProvider(), key(row).isPresent() ? row.generation() : null));
    }

    String consent(String student, String recordId, String generation) {
        var expires = Instant.now().plusSeconds(300).getEpochSecond();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(cipher.encrypt(
            generation + "\n" + expires, consentBinding(student, recordId)));
    }

    boolean matchesConsent(String student, String recordId, String generation, String consent) {
        if (consent == null || consent.length() > 160 || !consent.matches("[A-Za-z0-9_-]+")) return false;
        try {
            return cipher.decrypt(Base64.getUrlDecoder().decode(consent), consentBinding(student, recordId))
                .map(ticket -> {
                    String[] fields = ticket.split("\n", -1);
                    return fields.length == 2 && generation.equals(fields[0])
                        && Long.parseLong(fields[1]) > Instant.now().getEpochSecond();
                }).orElse(false);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    boolean allows(String student, String classId, String generation, String payload) {
        return active(student, classId).filter(row -> row.generation().equals(generation)).flatMap(this::key)
            .map(secret -> AiProviderConnection.excludesKey(secret, payload)).orElse(false);
    }

    Optional<String> complete(String student, String classId, String generation, String system, String user, int maxTokens) {
        return active(student, classId).filter(row -> row.generation().equals(generation)).flatMap(row ->
            key(row).flatMap(secret -> transport.completeIfAuthorized(
                row.connection().protocol(), row.connection().endpoint(), row.connection().model(),
                secret, system, user, maxTokens,
                () -> usage.beginAttempt(classId, student,
                    () -> active(student, classId).filter(latest -> latest.generation().equals(generation)).isPresent()))));
    }

    private Optional<Stored> active(String student, String classId) {
        if (classId == null) return Optional.empty();
        return db.find(CONFIGURATION + """
             AND c.status='ACTIVE' AND c.student_api_enabled=TRUE AND p.enabled=TRUE AND p.grant_valid AND EXISTS (
                SELECT 1 FROM class_membership member JOIN app_user student ON student.id=member.user_id
                WHERE member.class_id=c.id AND member.user_id=?
                    AND member.state='ACTIVE' AND student.role='STUDENT' AND student.status='ACTIVE'
             ) AND
            """ + PROVIDER_AUTHORIZED, classId, student)
            .map(row -> fromRow(classId, row)).filter(row -> !row.connection().officialProvider().isEmpty());
    }

    private Optional<Stored> find(String classId) {
        return db.find(CONFIGURATION, classId).map(row -> fromRow(classId, row));
    }

    private Stored fromRow(String classId, Map<String,Object> row) {
        var connection = new AiProviderConnection((String) row.get("protocol"),
            URI.create((String) row.get("endpoint")), (String) row.get("model"));
        return new Stored(classId, (String) row.get("provider_user_id"), connection,
            (byte[]) row.get("key_ciphertext"), Store.bool(row.get("enabled")), (String) row.get("generation"));
    }

    private Optional<String> key(Stored row) {
        return row.ciphertext()==null ? Optional.empty() : cipher.decrypt(row.ciphertext(), row.aad());
    }

    // Hold the provider's exact authorization until the class configuration commits.
    private ManagerGrant lockManager(String actor, String classId) {
        requireManager(actor,classId);
        db.row("SELECT id FROM school_class WHERE id=? AND status='ACTIVE' FOR UPDATE",classId);
        var account=db.find("SELECT role FROM app_user WHERE id=? AND status='ACTIVE' FOR SHARE",actor)
            .orElseThrow(ClassAiProviderService::managerDenied);
        String role=(String)account.get("role");
        return switch (role) {
            case "SUPER_ADMIN" -> new ManagerGrant(role,null,null);
            case "ADMIN" -> {
                var assignment=db.find("SELECT class_id FROM admin_class WHERE admin_id=? AND class_id=? FOR SHARE",actor,classId)
                    .orElseThrow(ClassAiProviderService::managerDenied);
                yield new ManagerGrant(role,null,(String)assignment.get("class_id"));
            }
            case "TEACHER" -> {
                var member=db.find("SELECT id FROM class_membership WHERE user_id=? AND class_id=? AND state='ACTIVE' FOR SHARE",actor,classId)
                    .orElseThrow(ClassAiProviderService::managerDenied);
                yield new ManagerGrant(role,(String)member.get("id"),null);
            }
            default -> throw managerDenied();
        };
    }

    private static ApiProblem managerDenied() {
        return new ApiProblem(403,"CLASS_ACCESS_DENIED","没有该班级的管理权限");
    }

    private void requireManager(String actor, String classId) {
        if (db.find("""
            SELECT c.id FROM school_class c JOIN app_user provider ON provider.id=?
            WHERE c.id=? AND c.status='ACTIVE' AND
            """ + PROVIDER_AUTHORIZED, actor, classId).isEmpty()) {
            throw managerDenied();
        }
    }

    private static String target(String classId) {
        return "CLASS:" + classId;
    }

    private static String consentBinding(String student, String recordId) {
        return String.join("\n", "class-ai-consent", student, recordId);
    }

    private record ManagerGrant(String role, String memberId, String adminClassId) {}

    record ClassChoice(String provider, String generation) {}

    private record Stored(String classId, String providerUserId, AiProviderConnection connection,
                          byte[] ciphertext, boolean enabled, String generation) {
        String aad() {
            return connection.binding(target(classId) + "\n" + providerUserId);
        }
    }
}
