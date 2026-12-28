package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 关键词模块 白盒测试（基本路径法 + TDD 风格）——复述 HINT / CHALLENGE 快照部分。
 *
 * <p>关键词快照随复述（recitation）冻结：HINT 模式允许逐步展示关键词（创建即冻结当前个人关键词，
 * 详情接口在材料可读时返回关键词列表）；CHALLENGE 模式第一阶段不展示关键词（创建时冻结空快照、
 * 详情接口隐藏关键词），封存首轮后第二阶段可通过 {@code challenge-keywords} 读取本次复述冻结的
 * 关键词快照。
 *
 * <pre>
 * 方法                     V(G)  独立路径                  测试用例
 * createDraft              2  H1..H2                     hintDraftFreezesCurrentKeywords、challengeDraftFreezesEmptySnapshot
 * sealFirst                1  C1                         sealFirstFreezesKeywordSnapshot
 * challengeKeywords        3  C2..C4                     challengeKeywordsReturnsFrozenSnapshot、
 *                                                       challengeKeywordsRejectsBeforeSeal、challengeKeywordsRejectsLegacyFlow
 * detail（关键词展示）      3  D1..D3                     detailShowsKeywordsInHintMode、detailHidesKeywordsInChallengeMode、
 *                                                       detailHidesKeywordsWhenInaccessible
 * </pre>
 */
class KeywordSnapshotTest {
    private static final String MATERIAL = "11111111-1111-4111-8111-111111111111";
    private static final String VERSION = "22222222-2222-4222-8222-222222222222";
    private static final String RECITATION = "33333333-3333-4333-8333-333333333333";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Store db = mock(Store.class);
    private final Materials materials = mock(Materials.class);
    private final Reviews reviews = mock(Reviews.class);
    private final ExpressionAnalysis analysis = mock(ExpressionAnalysis.class);
    private final ClassScope scope = mock(ClassScope.class);

    /** 生命周期用例：重写 detail，避免为断言快照而堆砌详情查询。 */
    private final Recitations lifecycle = new Recitations(db, materials, reviews, analysis, scope) {
        @Override public Map<String, Object> detail(String id) { return Map.of("id", id); }
    };
    /** 详情展示用例：使用真实的 {@link Recitations#detail}。 */
    private final Recitations recitations = new Recitations(db, materials, reviews, analysis, scope);

    @BeforeEach void stubJson() {
        when(db.json(any())).thenAnswer(inv -> toJson(inv.getArgument(0)));
        when(db.listJson(any())).thenAnswer(inv -> fromJsonList(inv.getArgument(0)));
    }

    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    private void login(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    // ─── 创建快照 createDraft ───

    @Test
    @DisplayName("快照 H1：HINT 模式创建时冻结当前个人关键词")
    void hintDraftFreezesCurrentKeywords() {
        login("learner", "STUDENT");
        stubCreatePrereqs();
        when(materials.words(VERSION)).thenReturn(List.of("细胞核", "线粒体"));

        lifecycle.create(Map.of("id", RECITATION, "versionId", VERSION, "mode", "HINT", "body", "复述正文"));

        var snapshot = ArgumentCaptor.forClass(String.class);
        verify(db).run(sqlContaining("INSERT INTO recitation", "keyword_snapshot", "VALUES"),
            eq(RECITATION), eq("learner"), eq(VERSION), eq("HINT"), eq("复述正文"),
            snapshot.capture(), isNull(), isNull(), isNull());
        assertEquals(List.of("细胞核", "线粒体"), fromJsonList(snapshot.getValue()));
    }

    @Test
    @DisplayName("快照 H2：CHALLENGE 模式第一阶段冻结空快照（不展示关键词）")
    void challengeDraftFreezesEmptySnapshot() {
        login("learner", "STUDENT");
        stubCreatePrereqs();

        lifecycle.create(Map.of("id", RECITATION, "versionId", VERSION, "mode", "CHALLENGE",
            "flow", Recitations.F3_FLOW, "body", "复述正文"));

        var snapshot = ArgumentCaptor.forClass(String.class);
        verify(db).run(sqlContaining("INSERT INTO recitation", "keyword_snapshot"),
            eq(RECITATION), eq("learner"), eq(VERSION), eq("CHALLENGE"), eq("复述正文"),
            snapshot.capture(), isNull(), isNull(), eq(Recitations.F3_FLOW));
        assertEquals(List.of(), fromJsonList(snapshot.getValue()));
        verify(materials, never()).words(VERSION);
    }

    // ─── 挑战封存 sealFirst / challengeKeywords ───

    @Test
    @DisplayName("挑战封存 C1：封存首轮时冻结本次个人关键词快照")
    void sealFirstFreezesKeywordSnapshot() {
        login("learner", "STUDENT");
        when(db.row("SELECT * FROM recitation WHERE id=? AND user_id=? AND deleted=FALSE FOR UPDATE", RECITATION, "learner"))
            .thenReturn(recitationRow("CHALLENGE", "DRAFT", false, false, 1));
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.words(VERSION)).thenReturn(List.of("细胞核"));

        lifecycle.sealFirst(RECITATION, Map.of("revision", 1, "body", "独立复述", "skipFirst", false));

        var snapshot = ArgumentCaptor.forClass(String.class);
        verify(db).run(sqlContaining("UPDATE recitation SET body=?", "keyword_snapshot=?", "challenge_sealed=TRUE"),
            eq("独立复述"), snapshot.capture(), eq(RECITATION));
        assertEquals(List.of("细胞核"), fromJsonList(snapshot.getValue()));
    }

    @Test
    @DisplayName("挑战关键词 C2：封存后读取冻结的关键词快照")
    void challengeKeywordsReturnsFrozenSnapshot() {
        login("learner", "STUDENT");
        when(db.row(contains("SELECT f3_flow,challenge_sealed,keyword_snapshot,version_id"), eq(RECITATION), eq("learner")))
            .thenReturn(challengeRow(Recitations.F3_FLOW, true, toJson(List.of("细胞核", "线粒体"))));
        when(materials.accessible(VERSION)).thenReturn(true);

        assertEquals(Map.of("terms", List.of("细胞核", "线粒体")), recitations.challengeKeywords(RECITATION));
    }

    @Test
    @DisplayName("挑战关键词 C3：未封存时读取快照 → 409 CONFLICT")
    void challengeKeywordsRejectsBeforeSeal() {
        login("learner", "STUDENT");
        when(db.row(contains("SELECT f3_flow,challenge_sealed,keyword_snapshot,version_id"), eq(RECITATION), eq("learner")))
            .thenReturn(challengeRow(Recitations.F3_FLOW, false, null));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.challengeKeywords(RECITATION));

        assertEquals(409, problem.status);
        assertEquals("CONFLICT", problem.code);
    }

    @Test
    @DisplayName("挑战关键词 C4：非 F3 流程（无封存概念）→ 409 CONFLICT")
    void challengeKeywordsRejectsLegacyFlow() {
        login("learner", "STUDENT");
        when(db.row(contains("SELECT f3_flow,challenge_sealed,keyword_snapshot,version_id"), eq(RECITATION), eq("learner")))
            .thenReturn(challengeRow(null, true, null));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.challengeKeywords(RECITATION));

        assertEquals(409, problem.status);
    }

    // ─── 详情展示 detail（HINT 展示 / CHALLENGE 隐藏 / 不可读隐藏） ───

    @Test
    @DisplayName("展示 D1：HINT 模式且材料可读 → 返回关键词列表")
    void detailShowsKeywordsInHintMode() {
        login("learner", "STUDENT");
        when(db.row(contains("SELECT r.id,r.mode,r.keyword_snapshot AS keywords"), eq(RECITATION), eq("learner")))
            .thenReturn(detailRow("HINT", null, false, toJson(List.of("细胞核", "线粒体"))));
        when(materials.accessible(VERSION)).thenReturn(true);

        Map<String, Object> result = recitations.detail(RECITATION);

        assertEquals(List.of("细胞核", "线粒体"), result.get("keywords"));
        assertEquals(true, result.get("materialAccessible"));
    }

    @Test
    @DisplayName("展示 D2：CHALLENGE 模式第一阶段不展示关键词")
    void detailHidesKeywordsInChallengeMode() {
        login("learner", "STUDENT");
        when(db.row(contains("SELECT r.id,r.mode,r.keyword_snapshot AS keywords"), eq(RECITATION), eq("learner")))
            .thenReturn(detailRow("CHALLENGE", Recitations.F3_FLOW, false, toJson(List.of("细胞核"))));
        when(materials.accessible(VERSION)).thenReturn(true);

        Map<String, Object> result = recitations.detail(RECITATION);

        assertFalse(result.containsKey("keywords"));
    }

    @Test
    @DisplayName("展示 D3：材料不可读时同样不展示关键词")
    void detailHidesKeywordsWhenInaccessible() {
        login("learner", "STUDENT");
        when(db.row(contains("SELECT r.id,r.mode,r.keyword_snapshot AS keywords"), eq(RECITATION), eq("learner")))
            .thenReturn(detailRow("HINT", null, false, toJson(List.of("细胞核"))));
        when(materials.accessible(VERSION)).thenReturn(false);

        Map<String, Object> result = recitations.detail(RECITATION);

        assertFalse(result.containsKey("keywords"));
        assertEquals(false, result.get("materialAccessible"));
    }

    // ─── helpers ───

    private void stubCreatePrereqs() {
        when(db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE", "learner")).thenReturn(Map.of("id", "learner"));
        when(db.find("SELECT user_id,version_id,mode,deleted,f3_flow FROM recitation WHERE id=? FOR UPDATE", RECITATION))
            .thenReturn(Optional.empty());
        when(db.row("SELECT id FROM material_version WHERE id=? FOR UPDATE", VERSION)).thenReturn(Map.of("id", VERSION));
        when(materials.version(VERSION)).thenReturn(Map.of(
            "id", MATERIAL, "versionId", VERSION, "archived", false, "parseStatus", "READY"));
        when(materials.pointRows(VERSION)).thenReturn(List.of(Map.of("id", "p1", "pointText", "知识点")));
    }

    private static Map<String, Object> recitationRow(String mode, String state, boolean sealed, boolean started, int revision) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("f3_flow", Recitations.F3_FLOW);
        row.put("mode", mode);
        row.put("state", state);
        row.put("challenge_sealed", sealed);
        row.put("assessment_started", started);
        row.put("version_id", VERSION);
        row.put("revision", revision);
        return row;
    }

    private static Map<String, Object> detailRow(String mode, String flow, boolean sealed, String keywordsJson) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", RECITATION);
        row.put("mode", mode);
        row.put("keywords", keywordsJson);
        row.put("stage", "DRAFT");
        row.put("challengeSealed", sealed);
        row.put("flow", flow);
        row.put("supplementBody", null);
        row.put("versionId", VERSION);
        row.put("content", "正文");
        row.put("aiResult", null);
        row.put("text", "复述");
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
}
