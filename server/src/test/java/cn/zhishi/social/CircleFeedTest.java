package cn.zhishi.social;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import cn.zhishi.moderation.SensitiveWords;
import cn.zhishi.study.Studies;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 学习圈子模块 白盒测试（基本路径法）——{@link Circle} 成果流 / 详情 / 管理列表 / 分享目标 / 发布资格 / 图片访问。
 *
 * <p>{@code list()} 按班级、mine、收藏、课程、标签、日期组合过滤公开成果；{@code detail()} 返回成果详情并
 * 按 viewer 标注 mine / images / liked / saved、剥离他人 recordId；评论可见性随成果公开状态收紧到作者本人；
 * {@code moderation()}/{@code moderationDetail()} 供教师 / 管理员查看含隐藏与待审状态；{@code shareTargets()}
 * 返回复述可发布班级；{@code eligibility()} 返回成果发布资格；{@code image()} 只向有权限者返回已审核图片。
 *
 * <pre>
 * 方法              V(G)  独立路径  测试用例
 * list                8  L1..L6   listDefaultFiltersToClassAndPublic、listMineFiltersOwner、
 *                                 listBookmarkedFiltersBookmark、listCourseAndTagFilters、listRejectsInvalidDate
 * detail              3  D1..D3   detailMarksOwnPost、detailStripsRecordIdForOtherStudent、
 *                                 detailRestrictsCommentsToOwnerWhenPrivate
 * moderation          1  M1       moderationListsAllStates
 * moderationDetail    1  M2       moderationDetailIncludesHiddenComments
 * shareTargets        2  S1..S2   shareTargetsReturnsEmptyWhenIncomplete、shareTargetsReturnsClassesWhenComplete
 * eligibility         3  E1..E3   eligibilityReturnsEligible、eligibilityRejectsWithoutClass、eligibilityRejectsInvalidKind
 * image               1  I1       imageServesCleanImage
 * </pre>
 */
class CircleFeedTest {
    private static final String CID = "00000000-0000-0000-0000-000000000010";
    private static final String UID = "00000000-0000-0000-0000-000000000030";
    private static final String OTHER = "00000000-0000-0000-0000-000000000031";
    private static final String POST = "00000000-0000-0000-0000-000000000040";
    private static final String RECORD = "00000000-0000-0000-0000-000000000060";
    private static final String IMG = "00000000-0000-0000-0000-000000000070";

    private final Store db = mock(Store.class);
    private final Studies studies = mock(Studies.class);
    private Circle circle;

    @BeforeEach
    void login() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(UID, "STUDENT", "ACTIVE", false), null, List.of()));
        var request = new MockHttpServletRequest();
        request.setAttribute(ClassScope.class.getName() + ".scope", CID);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        circle = new Circle(new SensitiveWords(List.of("刷单返现")), db, studies, mock(PostImages.class),
            mock(SocialPolicy.class), mock(Notices.class), mock(ClassScope.class), "Asia/Shanghai");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());
        when(db.find(anyString(), any(Object[].class))).thenReturn(Optional.empty());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    // ─── 成果流 list：V(G)=8 ───

    @Test
    @DisplayName("列表 L1：默认（mine=false）→ 限定本班公开成果")
    void listDefaultFiltersToClassAndPublic() {
        circle.list("", "", false, "", false);
        verify(db).list(argThat(sql -> sql.contains("WHERE p.class_id=?")
            && sql.contains("p.visibility='PUBLIC'") && sql.contains("NOT p.visibility_locked")),
            eq(CID), eq(UID));
    }

    @Test
    @DisplayName("列表 L2：mine=true → 只按 owner 过滤，不再叠加公开可见性")
    void listMineFiltersOwner() {
        circle.list("", "", true, "", false);
        verify(db).list(argThat(sql -> sql.contains("AND p.owner_id=?") && !sql.contains("p.owner_id=? AND p.state='ACTIVE'")),
            eq(CID), eq(UID));
    }

    @Test
    @DisplayName("列表 L3：bookmarked=true → 叠加收藏 EXISTS 过滤")
    void listBookmarkedFiltersBookmark() {
        circle.list("", "", false, "", true);
        verify(db).list(argThat(sql -> sql.contains("kind='BOOKMARK'") && sql.contains("p.visibility='PUBLIC'")),
            eq(CID), eq(UID), eq(UID));
    }

    @Test
    @DisplayName("列表 L4：course + tag → 叠加课程与标签过滤")
    void listCourseAndTagFilters() {
        circle.list("DNA", "", false, "生物", false);
        verify(db).list(argThat(sql -> sql.contains("p.course=?") && sql.contains("JSON_CONTAINS")),
            eq(CID), eq(UID), eq("生物"), eq("DNA"));
    }

    @Test
    @DisplayName("列表 L5：date 非法 → 400 日期格式无效")
    void listRejectsInvalidDate() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> circle.list("", "bad", false, "", false));
        assertEquals(400, problem.status);
        assertEquals("日期格式无效", problem.getMessage());
    }

    // ─── 成果详情 detail：V(G)=3 ───

    private Map<String, Object> postRow(String ownerId, boolean shared) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", POST);
        row.put("ownerId", ownerId);
        row.put("sharedWithClass", shared);
        row.put("tags", "[]");
        row.put("recordId", RECORD);
        return row;
    }

    @Test
    @DisplayName("详情 D1：作者查看本人成果 → mine=true 且保留 recordId")
    void detailMarksOwnPost() {
        when(db.row(contains("WHERE p.class_id=? AND p.id=? AND"), eq(CID), eq(POST), eq(UID)))
            .thenReturn(postRow(UID, true));

        Map<String, Object> result = circle.detail(POST);

        assertEquals(true, result.get("mine"));
        assertEquals(RECORD, result.get("recordId"));
        assertEquals(List.of(), result.get("images"));
        assertEquals(false, result.get("liked"));
        assertEquals(false, result.get("saved"));
        assertFalse(result.containsKey("ownerId"));
        assertFalse(result.containsKey("sharedWithClass"));
    }

    @Test
    @DisplayName("详情 D2：他人查看 → mine=false 且剥离 recordId")
    void detailStripsRecordIdForOtherStudent() {
        when(db.row(contains("WHERE p.class_id=? AND p.id=? AND"), eq(CID), eq(POST), eq(UID)))
            .thenReturn(postRow(OTHER, true));

        Map<String, Object> result = circle.detail(POST);

        assertEquals(false, result.get("mine"));
        assertFalse(result.containsKey("recordId"));
    }

    @Test
    @DisplayName("详情 D3：作者查看自己设为非公开的成果 → 评论仅限成果作者本人")
    void detailRestrictsCommentsToOwnerWhenPrivate() {
        when(db.row(contains("WHERE p.class_id=? AND p.id=? AND"), eq(CID), eq(POST), eq(UID)))
            .thenReturn(postRow(UID, false));

        circle.detail(POST);

        verify(db).list(argThat(sql -> sql.contains("c.owner_id=(SELECT p.owner_id FROM posts p WHERE p.id=c.post_id)")),
            eq(POST), eq(UID));
    }

    // ─── 管理列表 moderation / moderationDetail：V(G)=1 ───

    @Test
    @DisplayName("管理列表 M1：查询含 ACTIVE 与被举报/下架的 DELETED 成果")
    void moderationListsAllStates() {
        circle.moderation();
        verify(db).list(argThat(sql -> sql.contains("p.state='ACTIVE'") && sql.contains("post_reports")), eq(CID));
    }

    @Test
    @DisplayName("管理详情 M2：包含隐藏评论（includeHidden=true, shared=true）")
    void moderationDetailIncludesHiddenComments() {
        when(db.row(contains("WHERE p.class_id=? AND p.id=? AND"), eq(CID), eq(POST)))
            .thenReturn(postRow(UID, true));

        circle.moderationDetail(POST);

        verify(db).list(contains("FROM comments"), eq(POST));
    }

    // ─── 分享目标 shareTargets：V(G)=2 ───

    @Test
    @DisplayName("分享目标 S1：复述未完成 → 返回空列表")
    void shareTargetsReturnsEmptyWhenIncomplete() {
        when(db.row(contains("FROM recitation r"), eq(RECORD), eq(UID)))
            .thenReturn(Map.of("id", RECORD, "state", "DRAFT", "text", "初稿", "supplement_body", "",
                "material_state", "ACTIVE", "ratingCount", 1, "pointCount", 1));

        assertEquals(List.of(), circle.shareTargets(RECORD));
    }

    @Test
    @DisplayName("分享目标 S2：复述已完成 → 返回可发布班级列表")
    void shareTargetsReturnsClassesWhenComplete() {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("id", RECORD);
        rec.put("state", "COMPLETED");
        rec.put("text", "复述正文");
        rec.put("supplement_body", "");
        rec.put("owner_id", UID);
        rec.put("class_id", CID);
        rec.put("context_class_id", CID);
        rec.put("class_shared", true);
        rec.put("material_state", "ACTIVE");
        rec.put("ratingCount", 1);
        rec.put("pointCount", 1);
        when(db.row(contains("FROM recitation r"), eq(RECORD), eq(UID))).thenReturn(rec);
        when(db.list(contains("FROM school_class c JOIN class_membership"), any(Object[].class)))
            .thenReturn(List.of(Map.of("id", CID, "name", "班级")));

        assertEquals(List.of(Map.of("id", CID, "name", "班级")), circle.shareTargets(RECORD));
    }

    // ─── 发布资格 eligibility：V(G)=3 ───

    @Test
    @DisplayName("资格 E1：自习成果满足条件 → eligible=true")
    void eligibilityReturnsEligible() {
        when(db.find(contains("publish_enabled"), eq(CID))).thenReturn(Optional.of(Map.of("id", CID)));
        when(studies.shareReason(eq(RECORD), eq(false))).thenReturn(null);

        Map<String, Object> result = (Map<String, Object>) circle.eligibility("STUDY", RECORD, CID);

        assertEquals(true, result.get("eligible"));
        assertNull(result.get("reason"));
    }

    @Test
    @DisplayName("资格 E2：未选择班级 → 403 请先选择班级")
    void eligibilityRejectsWithoutClass() {
        RequestContextHolder.resetRequestAttributes();
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> circle.eligibility("STUDY", RECORD, null));
        assertEquals(403, problem.status);
        assertEquals("请先选择班级", problem.getMessage());
    }

    @Test
    @DisplayName("资格 E3：kind 非法 → 400")
    void eligibilityRejectsInvalidKind() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> circle.eligibility("INVALID", RECORD, CID));
        assertEquals(400, problem.status);
    }

    // ─── 图片访问 image：V(G)=1 ───

    @Test
    @DisplayName("图片 I1：已审核图片且有权访问 → 返回图片字节与 mime")
    void imageServesCleanImage() {
        byte[] data = new byte[]{1, 2, 3};
        when(db.row(contains("FROM images i LEFT JOIN posts p"), eq(IMG), eq(UID), eq(CID), eq(UID), eq("STUDENT")))
            .thenReturn(Map.of("mime", "image/png", "data", data));

        ResponseEntity<byte[]> response = circle.image(IMG);

        assertArrayEquals(data, response.getBody());
        assertEquals("image/png", response.getHeaders().getContentType().toString());
    }
}
