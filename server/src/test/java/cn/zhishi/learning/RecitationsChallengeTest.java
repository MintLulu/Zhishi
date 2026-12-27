package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 提示与挑战复述模块 白盒测试（基本路径法 + TDD 风格）——生命周期与不可变契约。
 *
 * <p>覆盖 {@link Recitations} 的「创建校验（READY 且至少一个知识点）」「HINT / CHALLENGE 模式」
 * 「CHALLENGE 两阶段（独立复述 → 封存 → 补充复述）」「复述绑定创建时选择的材料版本」以及
 * 「已封存 / 已完成数据不可非法修改」契约。关键词快照与详情展示见 {@link KeywordSnapshotTest}；
 * AI 对话问答见 {@link RecitationsAiChatTest}。
 *
 * <p>约定：每个「校验点」（会改变控制流的 {@code if} 或会抛异常的校验调用，如
 * {@code identifier}/{@code choice}/{@code str}/{@code requireRevision}/{@code accessible}/
 * {@code revision}/{@code conflict}/{@code missing}）计为一个判定节点，故 {@code V(G) = 判定节点数 + 1}。
 *
 * <pre>
 * 方法               V(G)  独立路径              测试用例
 * createDraft        10  C1..C10                hintCreatesForReadyVersion、challengeCreatesForReadyVersion、
 *                                               createRejectsArchivedVersion、createRejectsNonReadyVersion、
 *                                               createRejectsVersionWithoutPoints、createReopensExistingDraftIdempotently、
 *                                               createRejectsDifferentVersionBinding、createRejectsDifferentMode、
 *                                               createRejectsDifferentFlow、createRejectsForeignDraft
 * sealFirst           8  S1..S8                 sealFirstSealsWithBody、sealFirstAllowsExplicitSkip、
 *                                               sealFirstRejectsAlreadySealed、sealFirstRejectsHintMode、
 *                                               sealFirstRejectsStaleRevision、sealFirstRejectsMissingBody、
 *                                               sealFirstRejectsInconsistentSkip、sealFirstRejectsInaccessibleMaterial
 * update             10  U1..U10                updateEditsFirstRoundBody、updateEditsSupplementBodyAfterSeal、
 *                                               updateRejectsCompleted、updateRejectsStarted、updateRejectsStaleRevision、
 *                                               updateRejectsWrongFlow、updateRejectsMissingBody、updateRejectsBodyAfterSeal、
 *                                               updateRejectsMissingSupplement、updateRejectsSupplementBeforeSeal
 * evaluate            8  E1..E8                 evaluateStartsAssessment、evaluateRejectsMissingFlowInput、
 *                                               evaluateRejectsWrongFlow、evaluateRejectsStaleRevision、
 *                                               evaluateRejectsInaccessibleMaterial、evaluateRejectsUnsealedChallenge、
 *                                               evaluateRejectsEmptyRecitation、evaluateIsIdempotentWhenStarted
 * complete           10  M1..M10                completeFinishesRecitation、completeIsIdempotentWhenDone、
 *                                               completeRejectsConflictingItemsWhenDone、completeRejectsMissingRevision、
 *                                               completeRejectsStaleRevision、completeRejectsBeforeAssessment、
 *                                               completeRejectsInaccessibleMaterial、completeRejectsEmptyRecitation、
 *                                               completeRejectsVersionWithoutPoints、completeRejectsIncompleteRatings
 * challengeKeywords   1  K1                     challengeKeywordsRejectsInaccessibleMaterial
 * </pre>
 */
class RecitationsChallengeTest {
    private static final String MATERIAL = "11111111-1111-4111-8111-111111111111";
    private static final String VERSION = "22222222-2222-4222-8222-222222222222";
    private static final String RECITATION = "33333333-3333-4333-8333-333333333333";
    private static final String REVIEW = "44444444-4444-4444-8444-444444444444";
    private static final String FLOW = Recitations.F3_FLOW;
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String APP_USER_LOCK = "SELECT id FROM app_user WHERE id=? FOR UPDATE";
    private static final String EXISTING_FIND = "SELECT user_id,version_id,mode,deleted,f3_flow FROM recitation WHERE id=? FOR UPDATE";
    private static final String VERSION_LOCK = "SELECT id FROM material_version WHERE id=? FOR UPDATE";
    private static final String LOCK = "SELECT * FROM recitation WHERE id=? AND user_id=? AND deleted=FALSE FOR UPDATE";

    private final Store db = mock(Store.class);
    private final Materials materials = mock(Materials.class);
    private final Reviews reviews = mock(Reviews.class);
    private final ExpressionAnalysis analysis = mock(ExpressionAnalysis.class);
    private final ClassScope scope = mock(ClassScope.class);

    /** 生命周期用例：重写 detail，避免为断言写库副作用而堆砌详情查询。 */
    private final Recitations recitations = new Recitations(db, materials, reviews, analysis, scope) {
        @Override public Map<String, Object> detail(String id) { return Map.of("id", id); }
    };

    @BeforeEach void stubJson() {
        when(db.json(any())).thenAnswer(inv -> toJson(inv.getArgument(0)));
        when(db.listJson(any())).thenAnswer(inv -> fromJsonList(inv.getArgument(0)));
        when(db.jsonObject(any())).thenAnswer(inv -> fromJsonObject(inv.getArgument(0)));
    }

    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    private void login(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    // ─── 创建 createDraft：V(G)=10（mode / flow / 幂等重开 / 归属 / 绑定 / 归档 / READY+知识点） ───

    @Test
    @DisplayName("创建 C1：READY 且有知识点的版本 → HINT 模式创建复述")
    void hintCreatesForReadyVersion() {
        login("learner", "STUDENT");
        stubCreatePrereqs();
        when(materials.words(VERSION)).thenReturn(List.of("细胞核"));

        recitations.create(Map.of("id", RECITATION, "versionId", VERSION, "mode", "HINT", "body", "复述正文"));

        verify(db).run(sqlContaining("INSERT INTO recitation", "VALUES"),
            eq(RECITATION), eq("learner"), eq(VERSION), eq("HINT"), eq("复述正文"),
            any(), isNull(), isNull(), isNull());
        verify(materials).words(VERSION);
    }

    @Test
    @DisplayName("创建 C2：READY 且有知识点的版本 → CHALLENGE(F3) 模式创建复述")
    void challengeCreatesForReadyVersion() {
        login("learner", "STUDENT");
        stubCreatePrereqs();

        recitations.create(Map.of("id", RECITATION, "versionId", VERSION, "mode", "CHALLENGE",
            "flow", FLOW, "body", "复述正文"));

        verify(db).run(sqlContaining("INSERT INTO recitation", "VALUES"),
            eq(RECITATION), eq("learner"), eq(VERSION), eq("CHALLENGE"), eq("复述正文"),
            any(), isNull(), isNull(), eq(FLOW));
        verify(materials, never()).words(VERSION);
    }

    @Test
    @DisplayName("创建 C3：版本已归档 → 404")
    void createRejectsArchivedVersion() {
        login("learner", "STUDENT");
        stubCreatePrereqs();
        when(materials.version(VERSION)).thenReturn(Map.of("archived", true, "parseStatus", "READY"));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.create(
            Map.of("id", RECITATION, "versionId", VERSION, "mode", "HINT", "body", "复述正文")));

        assertEquals(404, problem.status);
        verify(db, never()).run(startsWith("INSERT INTO recitation"), any(Object[].class));
    }

    @Test
    @DisplayName("创建 C4：版本解析状态非 READY → 422 NO_KNOWLEDGE_POINTS")
    void createRejectsNonReadyVersion() {
        login("learner", "STUDENT");
        stubCreatePrereqs();
        when(materials.version(VERSION)).thenReturn(Map.of("archived", false, "parseStatus", "AWAITING_CONFIRMATION"));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.create(
            Map.of("id", RECITATION, "versionId", VERSION, "mode", "HINT", "body", "复述正文")));

        assertEquals(422, problem.status);
        assertEquals("NO_KNOWLEDGE_POINTS", problem.code);
        verify(db, never()).run(startsWith("INSERT INTO recitation"), any(Object[].class));
    }

    @Test
    @DisplayName("创建 C5：版本无知识点 → 422 NO_KNOWLEDGE_POINTS")
    void createRejectsVersionWithoutPoints() {
        login("learner", "STUDENT");
        stubCreatePrereqs();
        when(materials.pointRows(VERSION)).thenReturn(List.of());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.create(
            Map.of("id", RECITATION, "versionId", VERSION, "mode", "HINT", "body", "复述正文")));

        assertEquals(422, problem.status);
        assertEquals("NO_KNOWLEDGE_POINTS", problem.code);
    }

    @Test
    @DisplayName("创建 C6：同一绑定（版本/模式/流程）重复请求 → 幂等返回详情")
    void createReopensExistingDraftIdempotently() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.find(eq(EXISTING_FIND), eq(RECITATION)))
            .thenReturn(Optional.of(existingRow("learner", VERSION, "HINT", false, null)));

        Map<String, Object> result = recitations.create(
            Map.of("id", RECITATION, "versionId", VERSION, "mode", "HINT", "body", "复述正文"));

        assertEquals(RECITATION, result.get("id"));
        verify(db, never()).run(startsWith("INSERT INTO recitation"), any(Object[].class));
    }

    @Test
    @DisplayName("创建 C7：同 id 但版本不同 → 409（复述绑定创建时选择的材料版本）")
    void createRejectsDifferentVersionBinding() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.find(eq(EXISTING_FIND), eq(RECITATION)))
            .thenReturn(Optional.of(existingRow("learner", "different-version", "HINT", false, null)));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.create(
            Map.of("id", RECITATION, "versionId", VERSION, "mode", "HINT", "body", "复述正文")));

        assertEquals(409, problem.status);
        assertEquals("REVISION_CONFLICT", problem.code);
    }

    @Test
    @DisplayName("创建 C8：同 id 但模式不同 → 409 REVISION_CONFLICT")
    void createRejectsDifferentMode() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.find(eq(EXISTING_FIND), eq(RECITATION)))
            .thenReturn(Optional.of(existingRow("learner", VERSION, "CHALLENGE", false, FLOW)));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.create(
            Map.of("id", RECITATION, "versionId", VERSION, "mode", "HINT", "body", "复述正文")));

        assertEquals(409, problem.status);
        assertEquals("REVISION_CONFLICT", problem.code);
    }

    @Test
    @DisplayName("创建 C9：同 id 但流程不同 → 409 REVISION_CONFLICT")
    void createRejectsDifferentFlow() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.find(eq(EXISTING_FIND), eq(RECITATION)))
            .thenReturn(Optional.of(existingRow("learner", VERSION, "HINT", false, FLOW)));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.create(
            Map.of("id", RECITATION, "versionId", VERSION, "mode", "HINT", "body", "复述正文")));

        assertEquals(409, problem.status);
        assertEquals("REVISION_CONFLICT", problem.code);
    }

    @Test
    @DisplayName("创建 C10：他人/已删除的草稿 → 404")
    void createRejectsForeignDraft() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.find(eq(EXISTING_FIND), eq(RECITATION)))
            .thenReturn(Optional.of(existingRow("someone-else", VERSION, "HINT", false, null)));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.create(
            Map.of("id", RECITATION, "versionId", VERSION, "mode", "HINT", "body", "复述正文")));

        assertEquals(404, problem.status);
    }

    // ─── 封存首轮 sealFirst：V(G)=8（enhanced/CHALLENGE/DRAFT/未封存/未自评 · 修订 · body · skipFirst · 可读） ───

    @Test
    @DisplayName("封存 S1：填写独立复述后封存首轮 → challenge_sealed=TRUE")
    void sealFirstSealsWithBody() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", false, false, 1));
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.words(VERSION)).thenReturn(List.of("细胞核"));

        recitations.sealFirst(RECITATION, Map.of("revision", 1, "body", "独立复述", "skipFirst", false));

        verify(db).run(sqlContaining("UPDATE recitation SET body=?", "challenge_sealed=TRUE"),
            eq("独立复述"), any(), eq(RECITATION));
    }

    @Test
    @DisplayName("封存 S2：明确跳过（空首轮 + skipFirst=true）→ 封存")
    void sealFirstAllowsExplicitSkip() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", false, false, 1));
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.words(VERSION)).thenReturn(List.of());

        recitations.sealFirst(RECITATION, Map.of("revision", 1, "body", "", "skipFirst", true));

        verify(db).run(sqlContaining("UPDATE recitation SET body=?", "challenge_sealed=TRUE"),
            eq(""), any(), eq(RECITATION));
    }

    @Test
    @DisplayName("封存 S3：已封存再次封存 → 409（封存后首轮不可再改）")
    void sealFirstRejectsAlreadySealed() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, false, 1));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.sealFirst(
            RECITATION, Map.of("revision", 1, "body", "独立复述", "skipFirst", false)));

        assertEquals(409, problem.status);
        assertEquals("REVISION_CONFLICT", problem.code);
    }

    @Test
    @DisplayName("封存 S4：非 CHALLENGE 模式 → 409")
    void sealFirstRejectsHintMode() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("HINT", "DRAFT", false, false, 1));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.sealFirst(
            RECITATION, Map.of("revision", 1, "body", "独立复述", "skipFirst", false)));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("封存 S5：修订号不一致 → 409")
    void sealFirstRejectsStaleRevision() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", false, false, 2));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.sealFirst(
            RECITATION, Map.of("revision", 1, "body", "独立复述", "skipFirst", false)));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("封存 S6：缺 body → 400")
    void sealFirstRejectsMissingBody() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", false, false, 1));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.sealFirst(RECITATION, Map.of("revision", 1, "skipFirst", true)));

        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("封存 S7：填了正文却声明跳过（skipFirst 与正文不一致）→ 400")
    void sealFirstRejectsInconsistentSkip() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", false, false, 1));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.sealFirst(
            RECITATION, Map.of("revision", 1, "body", "独立复述", "skipFirst", true)));

        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("封存 S8：材料不可读 → 404")
    void sealFirstRejectsInaccessibleMaterial() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", false, false, 1));
        when(materials.accessible(VERSION)).thenReturn(false);

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.sealFirst(
            RECITATION, Map.of("revision", 1, "body", "独立复述", "skipFirst", false)));

        assertEquals(404, problem.status);
    }

    // ─── 更新 update：V(G)=10（DRAFT/未自评 · 修订 · flow · 封存分支 · body/supplementBody） ───

    @Test
    @DisplayName("更新 U1：第一阶段（未封存）更新独立复述正文")
    void updateEditsFirstRoundBody() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", false, false, 1));

        recitations.update(RECITATION, Map.of("revision", 1, "flow", FLOW, "body", "新独立复述"));

        verify(db).run(sqlContaining("UPDATE recitation SET body=?", "revision=revision+1"),
            eq("新独立复述"), eq(RECITATION));
    }

    @Test
    @DisplayName("更新 U2：第二阶段（已封存）补充复述")
    void updateEditsSupplementBodyAfterSeal() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, false, 1));

        recitations.update(RECITATION, Map.of("revision", 1, "flow", FLOW, "supplementBody", "看词补充"));

        verify(db).run(sqlContaining("UPDATE recitation SET supplement_body=?", "revision=revision+1"),
            eq("看词补充"), eq(RECITATION));
    }

    @Test
    @DisplayName("更新 U3：已完成复述不可修改 → 409")
    void updateRejectsCompleted() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "COMPLETED", true, true, 1));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.update(
            RECITATION, Map.of("revision", 1, "flow", FLOW, "body", "改")));

        assertEquals(409, problem.status);
        assertEquals("REVISION_CONFLICT", problem.code);
    }

    @Test
    @DisplayName("更新 U4：已进入自评不可修改 → 409")
    void updateRejectsStarted() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, true, 1));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.update(
            RECITATION, Map.of("revision", 1, "flow", FLOW, "supplementBody", "改")));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("更新 U5：修订号不一致 → 409")
    void updateRejectsStaleRevision() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", false, false, 2));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.update(
            RECITATION, Map.of("revision", 1, "flow", FLOW, "body", "改")));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("更新 U6：enhanced 但 flow 非 F3 → 409")
    void updateRejectsWrongFlow() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", false, false, 1));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.update(
            RECITATION, Map.of("revision", 1, "flow", "LEGACY", "body", "改")));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("更新 U7：未封存却缺 body → 400")
    void updateRejectsMissingBody() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", false, false, 1));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.update(
            RECITATION, Map.of("revision", 1, "flow", FLOW)));

        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("更新 U8：封存后提交首轮正文 → 409（首轮不可再改）")
    void updateRejectsBodyAfterSeal() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, false, 1));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.update(
            RECITATION, Map.of("revision", 1, "flow", FLOW, "body", "改")));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("更新 U9：封存后缺补充正文 → 409")
    void updateRejectsMissingSupplement() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, false, 1));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.update(
            RECITATION, Map.of("revision", 1, "flow", FLOW)));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("更新 U10：未封存却提交补充正文 → 409")
    void updateRejectsSupplementBeforeSeal() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", false, false, 1));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.update(
            RECITATION, Map.of("revision", 1, "flow", FLOW, "body", "正文", "supplementBody", "补充")));

        assertEquals(409, problem.status);
    }

    // ─── 进入自评 evaluate：V(G)=8（input/flow · 修订 · DRAFT/未自评 · 可读 · 封存 · 正文） ───

    @Test
    @DisplayName("自评 E1：已封存且填写复述 → 进入自评")
    void evaluateStartsAssessment() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, false, 1));
        when(materials.accessible(VERSION)).thenReturn(true);

        recitations.evaluate(RECITATION, Map.of("revision", 1, "flow", FLOW));

        verify(db).run(sqlContaining("UPDATE recitation SET assessment_started=TRUE"), eq(RECITATION));
    }

    @Test
    @DisplayName("自评 E2：enhanced 流程缺输入 → 409")
    void evaluateRejectsMissingFlowInput() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, false, 1));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.evaluate(RECITATION, null));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("自评 E3：flow 非 F3 → 409")
    void evaluateRejectsWrongFlow() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, false, 1));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.evaluate(RECITATION, Map.of("revision", 1, "flow", "LEGACY")));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("自评 E4：修订号不一致 → 409")
    void evaluateRejectsStaleRevision() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, false, 2));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.evaluate(RECITATION, Map.of("revision", 1, "flow", FLOW)));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("自评 E5：材料不可读 → 404")
    void evaluateRejectsInaccessibleMaterial() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, false, 1));
        when(materials.accessible(VERSION)).thenReturn(false);

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.evaluate(RECITATION, Map.of("revision", 1, "flow", FLOW)));

        assertEquals(404, problem.status);
    }

    @Test
    @DisplayName("自评 E6：CHALLENGE 未封存 → 409（先封存独立复述）")
    void evaluateRejectsUnsealedChallenge() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", false, false, 1));
        when(materials.accessible(VERSION)).thenReturn(true);

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.evaluate(RECITATION, Map.of("revision", 1, "flow", FLOW)));

        assertEquals(409, problem.status);
        assertEquals("CONFLICT", problem.code);
    }

    @Test
    @DisplayName("自评 E7：两段均空 → 400")
    void evaluateRejectsEmptyRecitation() {
        login("learner", "STUDENT");
        Map<String, Object> row = recitationRow("CHALLENGE", "DRAFT", true, false, 1);
        row.put("body", "");
        row.put("supplement_body", null);
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(row);
        when(materials.accessible(VERSION)).thenReturn(true);

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.evaluate(RECITATION, Map.of("revision", 1, "flow", FLOW)));

        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("自评 E8：已进入自评 → 幂等返回（不再更新）")
    void evaluateIsIdempotentWhenStarted() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, true, 1));

        recitations.evaluate(RECITATION, Map.of("revision", 1, "flow", FLOW));

        verify(db, never()).run(startsWith("UPDATE recitation SET assessment_started"), any(Object[].class));
    }

    // ─── 完成 complete：V(G)=10（已完成幂等 · 修订 · 自评 · 可读 · 正文 · 知识点 · 完整性） ───

    @Test
    @DisplayName("完成 M1：提交全部自评后完成 → state=COMPLETED 并推进复习")
    void completeFinishesRecitation() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, true, 1));
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.pointRows(VERSION)).thenReturn(List.of(
            Map.of("id", "p1", "pointText", "点一"), Map.of("id", "p2", "pointText", "点二")));
        when(db.list(contains("FROM self_assessment a"), eq(RECITATION))).thenReturn(List.of(
            Map.of("knowledgePointId", "p1", "result", "MASTERED"),
            Map.of("knowledgePointId", "p2", "result", "UNSURE")));
        when(db.row(contains("GREATEST(CURRENT_TIMESTAMP"), eq("learner"), eq(VERSION)))
            .thenReturn(Map.of("completed", new Timestamp(1_700_000_000_000L)));

        recitations.complete(RECITATION, Map.of("revision", 1, "items", List.of(
            Map.of("knowledgePointId", "p1", "result", "MASTERED"),
            Map.of("knowledgePointId", "p2", "result", "UNSURE"))));

        verify(db).run(sqlContaining("UPDATE recitation SET state='COMPLETED'"), any(), eq(RECITATION));
        verify(reviews).apply(eq(RECITATION), eq(REVIEW), anyList());
    }

    @Test
    @DisplayName("完成 M2：已完成且无新评分 → 幂等返回（不重复排程）")
    void completeIsIdempotentWhenDone() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "COMPLETED", true, true, 2));

        recitations.complete(RECITATION, null);

        verify(db, never()).run(startsWith("UPDATE recitation SET state='COMPLETED'"), any(Object[].class));
        verify(reviews, never()).apply(anyString(), any(), anyList());
    }

    @Test
    @DisplayName("完成 M3：已完成但提交不同评分 → 409（完成数据不可非法修改）")
    void completeRejectsConflictingItemsWhenDone() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "COMPLETED", true, true, 2));
        when(db.list(contains("FROM self_assessment a"), eq(RECITATION)))
            .thenReturn(List.of(Map.of("knowledgePointId", "p1", "result", "MASTERED")));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.complete(
            RECITATION, Map.of("items", List.of(Map.of("knowledgePointId", "p1", "result", "UNSURE")))));

        assertEquals(409, problem.status);
        assertEquals("CONFLICT", problem.code);
    }

    @Test
    @DisplayName("完成 M4：enhanced 缺修订号 → 400")
    void completeRejectsMissingRevision() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, true, 1));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.complete(RECITATION, Map.of()));

        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("完成 M5：修订号不一致 → 409")
    void completeRejectsStaleRevision() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, true, 2));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.complete(RECITATION, Map.of("revision", 1)));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("完成 M6：未进入自评 → 409")
    void completeRejectsBeforeAssessment() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, false, 1));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.complete(RECITATION, Map.of("revision", 1)));

        assertEquals(409, problem.status);
        assertEquals("CONFLICT", problem.code);
    }

    @Test
    @DisplayName("完成 M7：材料不可读 → 404")
    void completeRejectsInaccessibleMaterial() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, true, 1));
        when(materials.accessible(VERSION)).thenReturn(false);

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.complete(RECITATION, Map.of("revision", 1)));

        assertEquals(404, problem.status);
    }

    @Test
    @DisplayName("完成 M8：未填写复述 → 422")
    void completeRejectsEmptyRecitation() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        Map<String, Object> row = recitationRow("CHALLENGE", "DRAFT", true, true, 1);
        row.put("body", "");
        row.put("supplement_body", null);
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(row);
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.pointRows(VERSION)).thenReturn(List.of(Map.of("id", "p1", "pointText", "点一")));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.complete(RECITATION, Map.of("revision", 1)));

        assertEquals(422, problem.status);
        assertEquals("BUSINESS_RULE_VIOLATION", problem.code);
    }

    @Test
    @DisplayName("完成 M9：当前版本无知识点 → 422")
    void completeRejectsVersionWithoutPoints() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, true, 1));
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.pointRows(VERSION)).thenReturn(List.of());

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.complete(RECITATION, Map.of("revision", 1)));

        assertEquals(422, problem.status);
        assertEquals("NO_KNOWLEDGE_POINTS", problem.code);
    }

    @Test
    @DisplayName("完成 M10：自评不完整（缺知识点）→ 409 ASSESSMENT_INCOMPLETE")
    void completeRejectsIncompleteRatings() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow("CHALLENGE", "DRAFT", true, true, 1));
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.pointRows(VERSION)).thenReturn(List.of(
            Map.of("id", "p1", "pointText", "点一"), Map.of("id", "p2", "pointText", "点二")));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.complete(
            RECITATION, Map.of("revision", 1, "items", List.of(Map.of("knowledgePointId", "p1", "result", "MASTERED")))));

        assertEquals(409, problem.status);
        assertEquals("ASSESSMENT_INCOMPLETE", problem.code);
    }

    // ─── 第二阶段提示词 challengeKeywords：V(G)=1（封存后材料不可读）───

    @Test
    @DisplayName("提示词 K1：封存后材料不可读 → 404")
    void challengeKeywordsRejectsInaccessibleMaterial() {
        login("learner", "STUDENT");
        when(db.row(contains("SELECT f3_flow,challenge_sealed,keyword_snapshot,version_id"), eq(RECITATION), eq("learner")))
            .thenReturn(challengeRow(FLOW, true, toJson(List.of("细胞核"))));
        when(materials.accessible(VERSION)).thenReturn(false);

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.challengeKeywords(RECITATION));

        assertEquals(404, problem.status);
    }

    // ─── helpers ───

    private void stubCreatePrereqs() {
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.find(eq(EXISTING_FIND), eq(RECITATION))).thenReturn(Optional.empty());
        when(db.row(eq(VERSION_LOCK), eq(VERSION))).thenReturn(Map.of("id", VERSION));
        when(materials.version(VERSION)).thenReturn(Map.of("id", MATERIAL, "versionId", VERSION, "archived", false, "parseStatus", "READY"));
        when(materials.pointRows(VERSION)).thenReturn(List.of(Map.of("id", "p1", "pointText", "知识点")));
    }

    private static Map<String, Object> existingRow(String owner, String versionId, String mode, boolean deleted, String flow) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("user_id", owner);
        row.put("version_id", versionId);
        row.put("mode", mode);
        row.put("deleted", deleted);
        row.put("f3_flow", flow);
        return row;
    }

    private static Map<String, Object> recitationRow(String mode, String state, boolean sealed, boolean started, int revision) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("f3_flow", FLOW);
        row.put("mode", mode);
        row.put("state", state);
        row.put("challenge_sealed", sealed);
        row.put("assessment_started", started);
        row.put("version_id", VERSION);
        row.put("revision", revision);
        row.put("body", "独立复述正文");
        row.put("supplement_body", null);
        row.put("ai_result", null);
        row.put("review_id", REVIEW);
        return row;
    }

    private static Map<String, Object> challengeRow(String f3Flow, boolean sealed, String snapshot) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("f3_flow", f3Flow);
        row.put("challenge_sealed", sealed);
        row.put("keyword_snapshot", snapshot);
        row.put("version_id", VERSION);
        return row;
    }

    private static String sqlContaining(String... fragments) {
        return argThat(sql -> {
            for (String fragment : fragments) {
                if (!sql.contains(fragment)) return false;
            }
            return true;
        });
    }

    private static String toJson(Object value) {
        try { return JSON.writeValueAsString(value); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private static List<String> fromJsonList(Object value) {
        try { return value == null ? List.of() : JSON.readValue(value.toString(), new TypeReference<List<String>>() {}); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private static Map<String, Object> fromJsonObject(Object value) {
        try { return value == null ? null : JSON.readValue(value.toString(), new TypeReference<Map<String, Object>>() {}); }
        catch (Exception e) { throw new RuntimeException(e); }
    }
}
