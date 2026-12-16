package cn.zhishi.social;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import cn.zhishi.core.Api;
import cn.zhishi.study.Studies;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CirclePublishGuardTest {
    private static final String CLASS_ID = "00000000-0000-0000-0000-000000000010";
    private static final String RECORD = "00000000-0000-0000-0000-000000000021";
    private static final String POST_ID = "00000000-0000-0000-0000-000000000022";
    private static final String OWNER = "00000000-0000-0000-0000-000000000030";

    private Store db;
    private Circle circle;
    private final List<String> writes = new ArrayList<>();

    @BeforeEach void login() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(new CurrentUser(OWNER,"STUDENT","ACTIVE",false),null,List.of()));
        var request = new MockHttpServletRequest();
        request.setAttribute(ClassScope.class.getName() + ".scope", CLASS_ID);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        db = mock(Store.class);
        when(db.run(anyString(), any(Object[].class))).thenAnswer(inv -> {
            writes.add(java.util.Arrays.stream(inv.getArguments()).map(String::valueOf)
                .collect(java.util.stream.Collectors.joining(" | ")));
            return 1;
        });
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());
        when(db.find(anyString(), any(Object[].class))).thenReturn(Optional.empty());
        circle = new Circle(new cn.zhishi.moderation.SensitiveWords(java.util.List.of("刷单返现")), db, new Studies(db, 60_000, 10, 8), mock(PostImages.class),
            new SocialPolicy(db), mock(Notices.class), mock(ClassScope.class), "Asia/Shanghai");
    }

    @AfterEach void logout() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test void unfinishedStudyCannotBePublished() {
        classroomOpen();
        when(db.row(contains("FROM studies"), eq(OWNER), eq(RECORD)))
            .thenReturn(study("RUNNING", 120_000, "已完成今日计划"));
        @SuppressWarnings("unchecked")
        var result = (Map<String,Object>) circle.eligibility("STUDY", RECORD, CLASS_ID);
        assertEquals(false, result.get("eligible"));
        assertEquals("请先结束自习", result.get("reason"));
        assertCreateRejected("STUDY", "请先结束自习");
        assertFalse(writes.stream().anyMatch(sql -> sql.contains("INSERT INTO posts")));
    }

    @Test void unfinishedRecitationCannotBePublished() {
        when(db.row(contains("FROM recitation r"), eq(RECORD), eq(OWNER)))
            .thenReturn(recitation("DRAFT", "初稿", 0, 1));
        @SuppressWarnings("unchecked")
        var result = (Map<String,Object>) circle.eligibility("RECITATION", RECORD, CLASS_ID);
        assertEquals(false, result.get("eligible"));
        assertEquals("请完成复述和知识点自评", result.get("reason"));
        assertCreateRejected("RECITATION", "请完成复述和知识点自评");
    }

    @Test void recitationWithoutFullSelfAssessmentCannotBePublished() {
        when(db.row(contains("FROM recitation r"), eq(RECORD), eq(OWNER)))
            .thenReturn(recitation("COMPLETED", "完整复述", 1, 2));
        @SuppressWarnings("unchecked")
        var result = (Map<String,Object>) circle.eligibility("RECITATION", RECORD, CLASS_ID);
        assertEquals(false, result.get("eligible"));
        assertEquals("请完成全部知识点自评", result.get("reason"));
    }

    @Test void publicFeedOmitsWithdrawnCopiesAndNeverSelectsRecitationBody() {
        when(db.list(anyString(), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            assertFalse(sql.contains("r.body") || sql.contains("supplement_body"),
                "circle feed must not leak private recitation text");
            assertTrue(sql.contains("p.state='ACTIVE'"), sql);
            assertTrue(sql.contains("p.visibility='PUBLIC'"), sql);
            return List.of();
        });
        circle.list("", "", false, "", false);
    }

    @Test void withdrawMarksPublicCopyDeletedWithoutTouchingRecitation() {
        when(db.row(startsWith("SELECT id FROM posts WHERE id=? AND owner_id=?"), eq(POST_ID), eq(OWNER), eq(CLASS_ID)))
            .thenReturn(Map.of("id", POST_ID));
        circle.withdraw(POST_ID);
        assertTrue(writes.stream().anyMatch(sql ->
            sql.contains("UPDATE posts SET state='DELETED'") && sql.contains("NOT visibility_locked")));
        assertFalse(writes.stream().anyMatch(sql -> sql.toLowerCase().contains("recitation")));
    }

    @Test void hideRequiresAReasonAndWritesAudit() {
        var missing = assertThrows(Api.Problem.class, () -> circle.hidePost(POST_ID, Map.of("reason", "  ")));
        assertEquals(400, missing.status);
        when(db.row(contains("FROM posts WHERE id=? AND class_id=?"), eq(POST_ID), eq(CLASS_ID)))
            .thenReturn(Map.of("state", "VISIBLE"));
        circle.hidePost(POST_ID, Map.of("reason", "不当内容"));
        assertTrue(writes.stream().anyMatch(sql -> sql.contains("visibility_locked=TRUE")));
        assertTrue(writes.stream().anyMatch(sql -> sql.contains("INSERT INTO audit") && sql.contains("POST_HIDE")));
    }

    @Test void anonymousCallerCannotPublish() {
        SecurityContextHolder.clearContext();
        var error = assertThrows(ApiProblem.class, () -> circle.create(Map.of(
            "kind", "STUDY", "recordId", RECORD, "text", "成果", "tags", List.of(), "images", List.of())));
        assertEquals(401, error.status);
        assertFalse(writes.stream().anyMatch(sql -> sql.contains("INSERT INTO posts")));
    }

    private void classroomOpen() {
        when(db.find(contains("publish_enabled"), eq(CLASS_ID)))
            .thenReturn(Optional.of(Map.of("id", CLASS_ID)));
    }

    private void assertCreateRejected(String kind, String message) {
        when(db.row(startsWith("SELECT id FROM app_user"), eq(OWNER))).thenReturn(Map.of("id", OWNER));
        var error = assertThrows(Api.Problem.class, () -> circle.create(Map.of(
            "kind", kind, "recordId", RECORD, "classId", CLASS_ID, "text", "学习成果",
            "tags", List.of(), "images", List.of())));
        assertEquals(409, error.status);
        assertEquals(message, error.getMessage());
    }

    private static Map<String,Object> study(String state, long confirmedMs, String summary) {
        var row = new java.util.LinkedHashMap<String,Object>();
        row.put("id", RECORD);
        row.put("state", state);
        row.put("confirmedMs", confirmedMs);
        row.put("summary", summary);
        row.put("lastMs", 0L);
        row.put("breakUntilMs", 0L);
        return row;
    }

    private static Map<String,Object> recitation(String state, String text, int ratings, int points) {
        var row = new java.util.LinkedHashMap<String,Object>();
        row.put("id", RECORD);
        row.put("state", state);
        row.put("text", text);
        row.put("supplement_body", "");
        row.put("owner_id", OWNER);
        row.put("class_id", CLASS_ID);
        row.put("context_class_id", CLASS_ID);
        row.put("class_shared", true);
        row.put("material_state", "ACTIVE");
        row.put("ratingCount", ratings);
        row.put("pointCount", points);
        return row;
    }
}
