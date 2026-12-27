package cn.zhishi.ai;

import static cn.zhishi.ai.ByokEndpoint.OPENAI_CHAT_COMPLETIONS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * AI 设置模块 白盒测试（基本路径法 + TDD 风格）——服务层。
 *
 * <p>覆盖四个测试目标：班级 AI 设置用于配置 Dify 服务来源、学生使用班级 Key 必须具有有效成员资格且
 * 班级配置启用并允许学生共享、个人 Key 仅当前学生本人可用、服务端不向客户端返回 API Key 明文。
 *
 * <p>约定：每个「校验点」（可能改变控制流的判定 / 会抛异常的校验）计为一个判定节点，故
 * {@code V(G) = 判定节点数 + 1}；密钥保密相关判定（明文不出现在地址/主机/模型、响应不含密钥）单独列出。
 *
 * <pre>
 * 类/方法                          V(G)  独立路径              测试用例
 * ClassAiProviderService.save       7  CS1..CS7             classSave* (6)
 * ClassAiProviderService.settings   2  CV1..CV2             classSettings* (2)
 * ClassAiProviderService.lockManager 6 CL1..CL6            manager* (3)
 * ClassAiProviderService.eligible   5  CE1..CE5             eligible* (5)
 * ClassAiProviderService.studentClasses 1 SC1               studentClasses* (1)
 * ClassAiProviderService.allows     5  CA1..CA5             allows* (5)
 * ClassAiProviderService.complete   4  CC1..CC4             complete* (4)
 * ClassAiProviderService.setStudentAccess 2 CSA1..CSA2     studentAccess* (2)
 * AiProviderService.save            6  PS1..PS6             personalSave* (6)
 * AiProviderService.settings        1  PV1                  personalSettings* (2)
 * AiProviderService.delete          1  PD1                  personalDelete*
 * AiProviderService.allows          5  PA1..PA5             personalAllows*
 * </pre>
 */
class AiSettingsServiceTest {
    private static final String OWNER = "student-a";
    private static final String CLASS = "class-a";
    private static final String PROVIDER = "teacher-a";
    private static final String ENDPOINT = "https://api.openai.com/v1/chat/completions";
    private static final String MODEL = "fixture-model";
    private static final String KEY = "fixture-key-secret";
    private static final String GENERATION = "class-config-a";

    private final Store db = mock(Store.class);
    private final ByokTransport transport = mock(ByokTransport.class);
    private final AiSettingsEnvelope envelopes = mock(AiSettingsEnvelope.class);
    private final ClassAiDailyUsage usage = mock(ClassAiDailyUsage.class);
    private final ProviderKeyCipher cipher = new ProviderKeyCipher(Base64.getEncoder().encodeToString(new byte[32]));
    private final ClassAiProviderService classes = new ClassAiProviderService(db, cipher, transport, envelopes, usage);
    private final AiProviderService personal = new AiProviderService(db, cipher, transport);

    // ─── 班级 AI 设置：save 配置 Dify 服务来源 ───

    @Test
    @DisplayName("班级保存 CS1：密钥存储不可用 → 503 AI_KEY_STORAGE_UNAVAILABLE")
    void classSaveRejectsWhenCipherUnavailable() {
        var unready = new ClassAiProviderService(db, new ProviderKeyCipher((SecretKeySpec) null), transport, envelopes, usage);
        adminManager();

        ApiProblem problem = assertThrows(ApiProblem.class, () -> unready.save(PROVIDER, CLASS, validClassInput(), true));

        assertEquals(503, problem.status);
        assertEquals("AI_KEY_STORAGE_UNAVAILABLE", problem.code);
        verify(db, never()).run(startsWith("INSERT INTO class_ai_settings"), any(Object[].class));
    }

    @Test
    @DisplayName("班级保存 CS2：字段集不合法或缺少 enabled → 400 VALIDATION_ERROR")
    void classSaveRejectsInvalidFieldsOrMissingEnabled() {
        adminManager();

        // 携带未授权字段
        ApiProblem extra = assertThrows(ApiProblem.class, () -> classes.save(PROVIDER, CLASS,
            Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT, "model", MODEL,
                "apiKey", KEY, "enabled", true, "hack", "x"), true));
        assertEquals(400, extra.status);

        // 缺少 enabled（字段集不含 enabled）
        ApiProblem missing = assertThrows(ApiProblem.class, () -> classes.save(PROVIDER, CLASS,
            Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT, "model", MODEL, "apiKey", KEY), true));
        assertEquals(400, missing.status);

        verify(db, never()).run(startsWith("INSERT INTO class_ai_settings"), any(Object[].class));
    }

    @Test
    @DisplayName("班级保存 CS3：非官方服务预设 → 400（班级只支持官方预设）")
    void classSaveRejectsNonOfficialProvider() {
        adminManager();
        String custom = "https://gateway.example.com/v1/chat/completions";

        ApiProblem problem = assertThrows(ApiProblem.class, () -> classes.save(PROVIDER, CLASS,
            Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", custom, "model", MODEL,
                "apiKey", KEY, "enabled", true), true));

        assertEquals(400, problem.status);
        assertTrue(problem.getMessage().contains("官方服务预设"), problem.getMessage());
        verify(db, never()).run(startsWith("INSERT INTO class_ai_settings"), any(Object[].class));
    }

    @Test
    @DisplayName("班级保存 CS4：未提交密钥且无法复用旧密钥 → 400；能复用则成功")
    void classSaveRequiresKeyOrReusableOldKey() {
        adminManager();
        var connection = new AiProviderConnection(OPENAI_CHAT_COMPLETIONS, URI.create(ENDPOINT), MODEL);

        // 旧配置不存在 → 无法复用
        when(db.find(configSql(), eq(CLASS))).thenReturn(Optional.empty());
        ApiProblem problem = assertThrows(ApiProblem.class, () -> classes.save(PROVIDER, CLASS,
            Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT, "model", MODEL,
                "apiKey", "", "enabled", true), true));
        assertEquals(400, problem.status);
        assertTrue(problem.getMessage().contains("服务密钥"), problem.getMessage());

        // 旧配置由同一提供者保存且协议/地址可复用 → 复用旧密钥成功
        when(db.find(configSql(), eq(CLASS))).thenReturn(Optional.of(classRow(PROVIDER, true)));
        when(db.find(usableSql(), eq(CLASS))).thenReturn(Optional.of(Map.of("id", CLASS)));
        Map<String, Object> result = classes.save(PROVIDER, CLASS,
            Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT, "model", MODEL,
                "apiKey", "", "enabled", true), true);
        assertEquals(true, result.get("configured"));
        verify(db).run(startsWith("INSERT INTO class_ai_settings"), eq(CLASS), eq(PROVIDER),
            eq(OPENAI_CHAT_COMPLETIONS), eq(ENDPOINT), eq(MODEL), any(byte[].class), eq(true),
            any(String.class), eq(PROVIDER), eq("ADMIN"), isNull(), isNull());
        assertEquals(KEY, cipher.decrypt(lastInsertedKey(), connection.binding("CLASS:" + CLASS + "\n" + PROVIDER))
            .orElseThrow());
    }

    @Test
    @DisplayName("班级保存 CS5：密钥混入地址/主机/模型 → 400（不写入）")
    void classSaveRejectsKeyEmbeddedInMetadata() {
        adminManager();

        ApiProblem problem = assertThrows(ApiProblem.class, () -> classes.save(PROVIDER, CLASS,
            Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT,
                "model", "namespace/" + KEY, "apiKey", KEY, "enabled", true), true));

        assertEquals(400, problem.status);
        assertFalse(problem.getMessage().contains(KEY));
        verify(db, never()).run(startsWith("INSERT INTO class_ai_settings"), any(Object[].class));
    }

    @Test
    @DisplayName("班级保存 CS6：合法配置 → 加密落库、返回视图且不泄露密钥")
    void classSaveEncryptsAndReturnsViewWithoutKey() {
        adminManager();
        when(db.find(configSql(), eq(CLASS))).thenReturn(Optional.of(classRow(PROVIDER, true)));
        when(db.find(usableSql(), eq(CLASS))).thenReturn(Optional.of(Map.of("id", CLASS)));

        Map<String, Object> result = classes.save(PROVIDER, CLASS, validClassInput(), true);

        // 落库为密文，可解密回明文
        assertEquals(KEY, cipher.decrypt(lastInsertedKey(),
            new AiProviderConnection(OPENAI_CHAT_COMPLETIONS, URI.create(ENDPOINT), MODEL)
                .binding("CLASS:" + CLASS + "\n" + PROVIDER)).orElseThrow());
        // 视图反映班级配置状态
        assertEquals(true, result.get("configured"));
        assertEquals(true, result.get("enabled"));
        assertEquals(true, result.get("usable"));
        assertEquals(false, result.get("reconfigurationRequired"));
        assertEquals(true, result.get("canRetainKey"));
        assertNoKeyExposure(result);
    }

    // ─── 班级 AI 设置：settings 视图 / 管理者授权 ───

    @Test
    @DisplayName("班级视图 CV1：无管理权限 → 403 CLASS_ACCESS_DENIED")
    void classSettingsRejectsNonManager() {
        when(db.find(managerSql(), eq(PROVIDER), eq(CLASS))).thenReturn(Optional.empty());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> classes.settings(PROVIDER, CLASS, true));

        assertEquals(403, problem.status);
        assertEquals("CLASS_ACCESS_DENIED", problem.code);
    }

    @Test
    @DisplayName("班级视图 CV2：已配置但停用 → 视图完整且不返回 API Key 明文")
    void classSettingsViewOmitsApiKey() {
        adminManager();
        when(db.find(configSql(), eq(CLASS))).thenReturn(Optional.of(classRow(PROVIDER, false)));
        when(db.find(usableSql(), eq(CLASS))).thenReturn(Optional.empty());

        Map<String, Object> result = classes.settings(PROVIDER, CLASS, true);

        assertEquals(true, result.get("configured"));
        assertEquals(false, result.get("enabled"));
        assertEquals(false, result.get("usable"));
        assertEquals(true, result.get("canRetainKey"));
        assertEquals(OPENAI_CHAT_COMPLETIONS, result.get("protocol"));
        assertEquals(ENDPOINT, result.get("endpoint"));
        assertEquals(MODEL, result.get("model"));
        assertNotNull(result.get("presets"), "presets 始终返回");
        assertNoKeyExposure(result);
    }

    // ─── 管理者授权 lockManager：ADMIN / TEACHER 成员 / 非成员 ───

    @Test
    @DisplayName("管理者 CL1：ADMIN 可保存班级配置")
    void adminMaySaveClassSettings() {
        adminManager();
        when(db.find(configSql(), eq(CLASS))).thenReturn(Optional.of(classRow(PROVIDER, true)));
        when(db.find(usableSql(), eq(CLASS))).thenReturn(Optional.of(Map.of("id", CLASS)));

        assertEquals(true, classes.save(PROVIDER, CLASS, validClassInput(), true).get("configured"));
    }

    @Test
    @DisplayName("管理者 CL2：TEACHER 非该班有效成员 → 403 CLASS_ACCESS_DENIED")
    void teacherWithoutActiveMembershipIsDenied() {
        // requireManager 通过（SQL 里已含成员资格），但提交事务内的成员锁重查失败
        when(db.find(managerSql(), eq(PROVIDER), eq(CLASS))).thenReturn(Optional.of(Map.of("id", CLASS)));
        when(db.row(schoolClassLock(), eq(CLASS))).thenReturn(Map.of("id", CLASS));
        when(db.find(roleSql(), eq(PROVIDER))).thenReturn(Optional.of(Map.of("role", "TEACHER")));
        when(db.find(memberLockSql(), eq(PROVIDER), eq(CLASS))).thenReturn(Optional.empty());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> classes.save(PROVIDER, CLASS, validClassInput(), true));

        assertEquals(403, problem.status);
        assertEquals("CLASS_ACCESS_DENIED", problem.code);
    }

    @Test
    @DisplayName("管理者 CL3：其他角色 → 403 CLASS_ACCESS_DENIED")
    void nonManagerRoleIsDenied() {
        when(db.find(managerSql(), eq(PROVIDER), eq(CLASS))).thenReturn(Optional.of(Map.of("id", CLASS)));
        when(db.row(schoolClassLock(), eq(CLASS))).thenReturn(Map.of("id", CLASS));
        when(db.find(roleSql(), eq(PROVIDER))).thenReturn(Optional.of(Map.of("role", "STUDENT")));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> classes.save(PROVIDER, CLASS, validClassInput(), true));

        assertEquals(403, problem.status);
        assertEquals("CLASS_ACCESS_DENIED", problem.code);
    }

    // ─── 学生使用班级 Key：成员资格 + 启用 + 允许共享 ───

    @Test
    @DisplayName("班级可用 CE1：有效学生 + 班级启用共享 → 返回非空 generation")
    void eligibleReturnsGenerationForActiveMember() {
        stubActive(classRow(PROVIDER, true));

        Optional<ClassAiProviderService.ClassChoice> choice = classes.eligible(OWNER, CLASS);

        assertTrue(choice.isPresent());
        assertEquals("OPENAI", choice.get().provider());
        assertEquals(GENERATION, choice.get().generation());
    }

    @Test
    @DisplayName("班级可用 CE2：无有效成员关系 / 班级未启用 → 不可用（SQL 条件过滤）")
    void eligibleRequiresMembershipAndEnabledClass() {
        // active 查询结果为空（成员关系或启用开关不满足）
        stubActive(null);
        assertTrue(classes.eligible(OWNER, CLASS).isEmpty());

        // 校验 SQL 强制限定成员资格、学生身份、班级/配置启用与允许共享
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(db).find(sql.capture(), eq(CLASS), eq(OWNER));
        String query = sql.getValue();
        assertTrue(query.contains("member.state='ACTIVE'"), "需有效成员关系");
        assertTrue(query.contains("student.role='STUDENT'"), "仅学生可使用班级 Key");
        assertTrue(query.contains("c.status='ACTIVE'"), "班级需 ACTIVE");
        assertTrue(query.contains("c.student_api_enabled=TRUE"), "需允许学生共享");
        assertTrue(query.contains("p.enabled=TRUE"), "班级配置需启用");
    }

    @Test
    @DisplayName("班级可用 CE3：非官方服务来源 → 不可用（即使配置存在）")
    void eligibleRejectsNonOfficialProvider() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("provider_user_id", PROVIDER);
        row.put("protocol", OPENAI_CHAT_COMPLETIONS);
        row.put("endpoint", "https://gateway.example.com/v1/chat/completions");
        row.put("model", MODEL);
        row.put("key_ciphertext", null);
        row.put("enabled", true);
        row.put("generation", GENERATION);
        stubActive(row);

        assertTrue(classes.eligible(OWNER, CLASS).isEmpty());
    }

    @Test
    @DisplayName("班级可用 CE4：classId 为空 → 不可用")
    void eligibleRejectsNullClass() {
        assertTrue(classes.eligible(OWNER, null).isEmpty());
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("班级可用 CE5：配置存在但密钥不可解密 → generation=null")
    void eligibleReturnsNullGenerationWhenKeyUnavailable() {
        stubActive(classRowWithoutKey());

        Optional<ClassAiProviderService.ClassChoice> choice = classes.eligible(OWNER, CLASS);

        assertTrue(choice.isPresent());
        assertEquals("OPENAI", choice.get().provider());
        assertNull(choice.get().generation());
    }

    @Test
    @DisplayName("学生班级 SC1：studentClasses 仅返回有效成员且启用共享的班级")
    void studentClassesFiltersActiveEnabledMembership() {
        when(db.list(studentClassesSql(), eq(OWNER))).thenReturn(List.of(
            Map.of("id", CLASS, "name", "算法一班")));

        List<Map<String, Object>> result = classes.studentClasses(OWNER);

        assertEquals(1, result.size());
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), eq(OWNER));
        String query = sql.getValue();
        assertTrue(query.contains("m.state='ACTIVE'"));
        assertTrue(query.contains("c.status='ACTIVE'"));
        assertTrue(query.contains("c.student_api_enabled"));
    }

    @Test
    @DisplayName("班级密钥 allows CA1：generation 匹配且负载不含密钥 → 放行")
    void allowsWhenGenerationMatchesAndPayloadClean() {
        stubActive(classRow(PROVIDER, true));

        assertTrue(classes.allows(OWNER, CLASS, GENERATION, "普通复述内容，无密钥"));
    }

    @Test
    @DisplayName("班级密钥 allows CA2：generation 不匹配 → 拒绝")
    void allowsRejectsStaleGeneration() {
        stubActive(classRow(PROVIDER, true));

        assertFalse(classes.allows(OWNER, CLASS, "class-config-stale", "普通内容"));
    }

    @Test
    @DisplayName("班级密钥 allows CA3：负载泄露密钥 → 拒绝（禁止密钥外发）")
    void allowsRejectsPayloadContainingKey() {
        stubActive(classRow(PROVIDER, true));

        assertFalse(classes.allows(OWNER, CLASS, GENERATION, "内容包含 " + KEY + " 泄露"));
    }

    @Test
    @DisplayName("班级密钥 allows CA4：无有效成员资格/未启用 → 拒绝")
    void allowsRejectsWhenNoActiveClass() {
        stubActive(null);

        assertFalse(classes.allows(OWNER, CLASS, GENERATION, "普通内容"));
    }

    @Test
    @DisplayName("班级密钥 allows CA5：密钥不可解密 → 拒绝")
    void allowsRejectsWhenKeyUndecryptable() {
        stubActive(classRowWithoutKey());

        assertFalse(classes.allows(OWNER, CLASS, GENERATION, "普通内容"));
    }

    @Test
    @DisplayName("班级补全 complete CC1：generation 不匹配 → 不调用传输层")
    void completeReturnsEmptyForStaleGeneration() {
        stubActive(classRow(PROVIDER, true));

        assertTrue(classes.complete(OWNER, CLASS, "class-config-stale", "system", "task", 100).isEmpty());
        verifyNoInteractions(transport);
    }

    @Test
    @DisplayName("班级补全 complete CC2：无有效成员资格 → 空（不调用传输层）")
    void completeReturnsEmptyWhenNoActiveClass() {
        stubActive(null);

        assertTrue(classes.complete(OWNER, CLASS, GENERATION, "system", "task", 100).isEmpty());
        verifyNoInteractions(transport);
    }

    @Test
    @DisplayName("班级补全 complete CC3：密钥不可解密 → 空（不调用传输层）")
    void completeReturnsEmptyWhenKeyUndecryptable() {
        stubActive(classRowWithoutKey());

        assertTrue(classes.complete(OWNER, CLASS, GENERATION, "system", "task", 100).isEmpty());
        verifyNoInteractions(transport);
    }

    @Test
    @DisplayName("班级补全 complete CC4：有效成员 + 启用 → 调用传输层并返回结果")
    void completeSendsWhenEligible() {
        stubActive(classRow(PROVIDER, true));
        when(transport.completeIfAuthorized(eq(OPENAI_CHAT_COMPLETIONS), eq(URI.create(ENDPOINT)), eq(MODEL), eq(KEY),
            eq("system"), eq("task"), eq(100), any())).thenReturn(Optional.of("ok"));

        assertEquals(Optional.of("ok"), classes.complete(OWNER, CLASS, GENERATION, "system", "task", 100));
    }

    // ─── 班级共享开关 setStudentAccess ───

    @Test
    @DisplayName("共享开关 CSA1：状态变化 → 轮换配置 generation")
    void setStudentAccessBumpsGenerationWhenChanged() {
        adminManager();
        when(db.run(startsWith("UPDATE school_class SET student_api_enabled"), eq(true), eq(CLASS), eq(true)))
            .thenReturn(1);

        assertEquals(Map.of("studentApiEnabled", true), classes.setStudentAccess(PROVIDER, CLASS, true));

        verify(db).run(startsWith("UPDATE class_ai_settings SET generation=?"), anyString(), eq(CLASS));
    }

    @Test
    @DisplayName("共享开关 CSA2：状态未变 → 不轮换 generation")
    void setStudentAccessSkipsGenerationWhenUnchanged() {
        adminManager();
        when(db.run(startsWith("UPDATE school_class SET student_api_enabled"), eq(false), eq(CLASS), eq(false)))
            .thenReturn(0);

        assertEquals(Map.of("studentApiEnabled", false), classes.setStudentAccess(PROVIDER, CLASS, false));

        verify(db, never()).run(startsWith("UPDATE class_ai_settings SET generation=?"), anyString(), eq(CLASS));
    }

    // ─── 个人 Key：仅当前学生本人可用 + 不返回明文 ───

    @Test
    @DisplayName("个人保存 PS1：密钥存储不可用 → 503")
    void personalSaveRejectsWhenCipherUnavailable() {
        var unready = new AiProviderService(db, new ProviderKeyCipher((SecretKeySpec) null), transport);

        ApiProblem problem = assertThrows(ApiProblem.class, () -> unready.save(OWNER, validPersonalInput()));

        assertEquals(503, problem.status);
        assertEquals("AI_KEY_STORAGE_UNAVAILABLE", problem.code);
    }

    @Test
    @DisplayName("个人保存 PS2：携带未授权字段 → 400")
    void personalSaveRejectsUnsupportedField() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> personal.save(OWNER,
            Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT, "model", MODEL,
                "apiKey", KEY, "enabled", true)));

        assertEquals(400, problem.status);
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("个人保存 PS3：未提交密钥且无旧密钥可复用 → 400")
    void personalSaveRejectsMissingKeyWithoutRetain() {
        when(db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE", OWNER)).thenReturn(Map.of("id", OWNER));
        when(db.find(personalSql(), eq(OWNER))).thenReturn(Optional.empty());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> personal.save(OWNER,
            Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT, "model", MODEL, "apiKey", "")));

        assertEquals(400, problem.status);
        assertTrue(problem.getMessage().contains("API Key"), problem.getMessage());
    }

    @Test
    @DisplayName("个人保存 PS4：未提交密钥但可复用旧密钥 → 复用成功")
    void personalSaveReusesOldKey() {
        when(db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE", OWNER)).thenReturn(Map.of("id", OWNER));
        when(db.find(personalSql(), eq(OWNER))).thenReturn(Optional.of(personalRow()));

        Map<String, Object> result = personal.save(OWNER,
            Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT, "model", MODEL, "apiKey", ""));

        assertEquals(true, result.get("configured"));
        verify(db).run(startsWith("INSERT INTO student_ai_settings"), eq(OWNER), eq(OPENAI_CHAT_COMPLETIONS),
            eq(ENDPOINT), eq(MODEL), any(byte[].class));
        assertNoKeyExposure(result);
    }

    @Test
    @DisplayName("个人保存 PS5：密钥混入地址/模型 → 400（不写入）")
    void personalSaveRejectsKeyEmbeddedInMetadata() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> personal.save(OWNER,
            Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT,
                "model", "namespace/" + KEY, "apiKey", KEY)));

        assertEquals(400, problem.status);
        assertFalse(problem.getMessage().contains(KEY));
        verify(db, never()).run(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("个人保存 PS6：合法配置 → 加密落库（仅绑定本人）且不返回明文")
    void personalSaveBindsEncryptedKeyToOwner() {
        when(db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE", OWNER)).thenReturn(Map.of("id", OWNER));
        when(db.find(personalSql(), eq(OWNER))).thenReturn(Optional.of(personalRow()));

        Map<String, Object> result = personal.save(OWNER, validPersonalInput());

        // 密钥以密文写入，且绑定 owner（仅当前学生本人）
        verify(db).run(startsWith("INSERT INTO student_ai_settings"), eq(OWNER), eq(OPENAI_CHAT_COMPLETIONS),
            eq(ENDPOINT), eq(MODEL), any(byte[].class));
        assertEquals(true, result.get("configured"));
        assertNoKeyExposure(result);
    }

    @Test
    @DisplayName("个人视图 PV1：已配置 → 仅返回元数据，不返回 API Key 明文")
    void personalSettingsOmitsApiKey() {
        when(db.find(personalSql(), eq(OWNER))).thenReturn(Optional.of(personalRow()));

        Map<String, Object> result = personal.settings(OWNER);

        assertEquals(true, result.get("configured"));
        assertEquals(OPENAI_CHAT_COMPLETIONS, result.get("protocol"));
        assertEquals(ENDPOINT, result.get("endpoint"));
        assertEquals(MODEL, result.get("model"));
        assertNoKeyExposure(result);
    }

    @Test
    @DisplayName("个人视图 PV2：未配置 → configured=false，仍返回预置与存储状态")
    void personalSettingsUnconfigured() {
        when(db.find(personalSql(), eq(OWNER))).thenReturn(Optional.empty());

        Map<String, Object> result = personal.settings(OWNER);

        assertEquals(false, result.get("configured"));
        assertFalse(result.containsKey("protocol"));
        assertFalse(result.containsKey("apiKey"));
        assertTrue(result.containsKey("presets"));
    }

    @Test
    @DisplayName("个人删除 PD1：仅删除当前学生的个人配置")
    void personalDeleteRemovesOnlyOwnSettings() {
        when(db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE", OWNER)).thenReturn(Map.of("id", OWNER));
        when(db.find(personalSql(), eq(OWNER))).thenReturn(Optional.empty());

        personal.delete(OWNER);

        verify(db).run("DELETE FROM student_ai_settings WHERE user_id=?", OWNER);
    }

    @Test
    @DisplayName("个人密钥 allows PA1：仅本人 + generation 匹配 + 负载无密钥 → 放行")
    void personalAllowsOnlyMatchingGeneration() {
        byte[] stored = cipher.encrypt(KEY, personalBinding());
        when(db.find(personalSql(), eq(OWNER))).thenReturn(Optional.of(Map.of(
            "protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT, "model", MODEL, "key_ciphertext", stored)));
        String generation = generation(stored);

        assertTrue(personal.allows(OWNER, generation, "普通内容"));
        assertFalse(personal.allows(OWNER, "stale-generation", "普通内容"));
        assertFalse(personal.allows(OWNER, generation, "内容包含 " + KEY));
    }

    @Test
    @DisplayName("个人密钥 allows PA4：未配置 → 拒绝")
    void personalAllowsRejectsWhenUnconfigured() {
        when(db.find(personalSql(), eq(OWNER))).thenReturn(Optional.empty());

        assertFalse(personal.allows(OWNER, "any-generation", "普通内容"));
    }

    @Test
    @DisplayName("个人密钥 allows PA5：密钥不可解密 → 拒绝")
    void personalAllowsRejectsWhenKeyUndecryptable() {
        byte[] garbage = new byte[]{1, 2, 3, 4, 5};
        when(db.find(personalSql(), eq(OWNER))).thenReturn(Optional.of(Map.of(
            "protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT, "model", MODEL, "key_ciphertext", garbage)));

        assertFalse(personal.allows(OWNER, generation(garbage), "普通内容"));
    }

    // ─── helpers ───

    private Map<String, Object> validClassInput() {
        return Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT, "model", MODEL,
            "apiKey", KEY, "enabled", true);
    }

    private Map<String, Object> validPersonalInput() {
        return Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT, "model", MODEL, "apiKey", KEY);
    }

    private Map<String, Object> classRow(String providerUserId, boolean enabled) {
        var connection = new AiProviderConnection(OPENAI_CHAT_COMPLETIONS, URI.create(ENDPOINT), MODEL);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("provider_user_id", providerUserId);
        row.put("protocol", OPENAI_CHAT_COMPLETIONS);
        row.put("endpoint", ENDPOINT);
        row.put("model", MODEL);
        row.put("key_ciphertext", cipher.encrypt(KEY, connection.binding("CLASS:" + CLASS + "\n" + providerUserId)));
        row.put("enabled", enabled);
        row.put("generation", GENERATION);
        return row;
    }

    private Map<String, Object> classRowWithoutKey() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("provider_user_id", PROVIDER);
        row.put("protocol", OPENAI_CHAT_COMPLETIONS);
        row.put("endpoint", ENDPOINT);
        row.put("model", MODEL);
        row.put("key_ciphertext", null);
        row.put("enabled", true);
        row.put("generation", GENERATION);
        return row;
    }

    private Map<String, Object> personalRow() {
        return Map.of("protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", ENDPOINT, "model", MODEL,
            "key_ciphertext", cipher.encrypt(KEY, personalBinding()));
    }

    private String personalBinding() {
        return new AiProviderConnection(OPENAI_CHAT_COMPLETIONS, URI.create(ENDPOINT), MODEL).binding(OWNER);
    }

    private byte[] lastInsertedKey() {
        ArgumentCaptor<byte[]> key = ArgumentCaptor.forClass(byte[].class);
        verify(db).run(startsWith("INSERT INTO class_ai_settings"), any(), any(), any(), any(), any(),
            key.capture(), any(), any(), any(), any(), any(), any());
        return key.getValue();
    }

    private void adminManager() {
        when(db.find(managerSql(), eq(PROVIDER), eq(CLASS))).thenReturn(Optional.of(Map.of("id", CLASS)));
        when(db.row(schoolClassLock(), eq(CLASS))).thenReturn(Map.of("id", CLASS));
        when(db.find(roleSql(), eq(PROVIDER))).thenReturn(Optional.of(Map.of("role", "ADMIN")));
    }

    private void stubActive(Map<String, Object> row) {
        when(db.find(activeSql(), eq(CLASS), eq(OWNER))).thenReturn(Optional.ofNullable(row));
    }

    private static void assertNoKeyExposure(Map<String, Object> response) {
        assertFalse(response.containsKey("apiKey"), "响应不得包含 apiKey 字段");
        assertFalse(response.containsKey("keyCiphertext"), "响应不得包含密钥密文");
        assertFalse(response.toString().contains(KEY), "响应不得泄露 API Key 明文");
    }

    private static String generation(byte[] ciphertext) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(ciphertext));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    // 班级配置视图的基础查询（不含 student_api_enabled，区别于 usable/active）
    private static String configSql() {
        return argThat(s -> s != null && s.contains("SELECT p.provider_user_id") && !s.contains("student_api_enabled"));
    }

    private static String usableSql() {
        return sql("student_api_enabled AND");
    }

    private static String activeSql() {
        return sql("student_api_enabled=TRUE");
    }

    private static String studentClassesSql() {
        return sql("FROM school_class c JOIN class_membership m", "c.student_api_enabled");
    }

    private static String managerSql() {
        return sql("SELECT c.id FROM school_class");
    }

    private static String schoolClassLock() {
        return sql("SELECT id FROM school_class", "FOR UPDATE");
    }

    private static String roleSql() {
        return sql("SELECT role FROM app_user");
    }

    private static String memberLockSql() {
        return sql("SELECT id FROM class_membership", "FOR SHARE");
    }

    private static String personalSql() {
        return sql("FROM student_ai_settings");
    }

    private static String sql(String... fragments) {
        return argThat(query -> {
            if (query == null) return false;
            for (String fragment : fragments) {
                if (!query.contains(fragment)) return false;
            }
            return true;
        });
    }
}
