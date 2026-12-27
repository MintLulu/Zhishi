package cn.zhishi.social;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 通知模块 {@link Notices} 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>支撑测试目标「通知模块用于向学生发送学习圈子举报处理结果和理由；即使原成果被设为
 * 非公开或删除，相关用户仍可以查看通知」。
 *
 * <p>关键点：{@link Notices#list()} 的可见性由一段固定的 {@code VISIBLE} 子查询决定——
 * {@code REPORT_RESULT}（举报处理结果）分支只依赖「举报人 + 已处理」或「发布者 + 已删除」，
 * 与 {@code p.state} / {@code p.visibility}（成果是否删除、是否公开）无关，因此成果被下架或
 * 删除后举报结果通知仍然可见。这里通过抓取生成的 SQL，断言该分支独立于成果公开状态。
 *
 * <pre>
 * 方法            V(G)  独立路径                                测试用例
 * list()            3  L1..L3（for 循环 + readFlag 数字/布尔）  list* (4)
 * read()            2  R1..R2（通知可见性校验）                 read* (2)
 * comment()         3  C1..C3（本人 + 评论/回复）               comment* (3)
 * report()          2  P1..P2（空接收人）                       report* (2)
 * moderation()      4  M1..M4（空白/本人 + 评论 + 理由）        moderation* (6)
 * </pre>
 */
class NoticesTest {
    private static final String CID = "00000000-0000-0000-0000-000000000010";
    private static final String MODERATOR = "00000000-0000-0000-0000-000000000020";
    private static final String OWNER = "00000000-0000-0000-0000-000000000030";
    private static final String POST = "00000000-0000-0000-0000-000000000040";
    private static final String COMMENT = "00000000-0000-0000-0000-000000000050";
    private static final String REPORT = "00000000-0000-0000-0000-000000000060";

    private final Store db = mock(Store.class);
    private final Notices notices = new Notices(db);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private void auth(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    /** 令 {@code viewer().cohort()} 返回指定班级（模拟已选中班级）。 */
    private void selectClass(String classId) {
        var request = new MockHttpServletRequest();
        request.setAttribute(ClassScope.class.getName() + ".scope", classId);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private static Map<String, Object> row(Object readFlag) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", "n-1");
        map.put("readFlag", readFlag);
        return map;
    }

    // ─── list()：V(G)=2（readFlag 为数字 / 布尔） ───

    @Test
    @DisplayName("通知列表 L1：无通知 → 返回空列表（循环不进入）")
    void listReturnsEmptyWhenNoNotices() {
        auth(OWNER, "STUDENT");
        selectClass(CID);
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());

        Object result = notices.list();

        assertTrue(result instanceof List);
        assertTrue(((List<?>) result).isEmpty());
    }

    @Test
    @DisplayName("通知列表 L1a：readFlag 为数字 → 映射为布尔 read（1→已读，0→未读）")
    void listMapsNumericReadFlag() {
        auth(OWNER, "STUDENT");
        selectClass(CID);
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of(row(1), row(0)));

        @SuppressWarnings("unchecked")
        var result = (List<Map<String, Object>>) notices.list();

        assertEquals(Boolean.TRUE, result.get(0).get("read"));
        assertFalse(result.get(0).containsKey("readFlag"), "readFlag 临时列应被移除");
        assertEquals(Boolean.FALSE, result.get(1).get("read"));
    }

    @Test
    @DisplayName("通知列表 L1b：readFlag 为布尔 → 原样保留（TRUE→已读，FALSE→未读）")
    void listMapsBooleanReadFlag() {
        auth(OWNER, "STUDENT");
        selectClass(CID);
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of(row(true), row(false)));

        @SuppressWarnings("unchecked")
        var result = (List<Map<String, Object>>) notices.list();

        assertEquals(Boolean.TRUE, result.get(0).get("read"));
        assertEquals(Boolean.FALSE, result.get(1).get("read"));
    }

    @Test
    @DisplayName("通知列表 L2：举报结果通知的可见性独立于成果公开/删除状态，并携带处理理由")
    void listVisibilityIncludesReportResultIndependentOfPostState() {
        auth(OWNER, "STUDENT");
        selectClass(CID);
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());

        notices.list();

        var sql = captureSql();
        // 接收人与班级作用域参数顺序正确
        verify(db).list(anyString(), eq(OWNER), eq(CID), eq(CID), eq(OWNER));
        // 举报结果通知对「举报人（已处理）」与「发布者（已删除）」可见
        assertTrue(sql.contains("REPORT_RESULT"), "应包含举报结果通知分支");
        assertTrue(sql.contains("r.reporter_id=n.recipient_id AND r.state<>'PENDING'"),
            "举报人应在举报被处理后仍可查看通知");
        assertTrue(sql.contains("r.publisher_id=n.recipient_id AND r.state='DELETED'"),
            "发布者应在成果被删除后仍可查看通知");
        // 处理结果标题与理由（resolution_reason）出现在通知内容中
        assertTrue(sql.contains("'举报已处理'"), "举报结果通知应显示处理结果标题");
        assertTrue(sql.contains("resolution_reason"), "举报结果通知应携带处理理由");
        // 举报结果分支不得被成果公开状态（visibility / p.state）所约束
        int reportIdx = sql.indexOf("REPORT_RESULT");
        int publicIdx = sql.indexOf("p.state='ACTIVE'");
        assertTrue(reportIdx >= 0 && publicIdx > reportIdx, "举报结果分支应位于成果公开状态约束之前");
        String reportBranch = sql.substring(reportIdx, publicIdx);
        assertFalse(reportBranch.contains("visibility"), "举报结果通知可见性不得依赖成果是否公开");
        assertFalse(reportBranch.contains("p.state"), "举报结果通知可见性不得依赖成果是否删除");
    }

    // ─── read()：V(G)=1 ───

    @Test
    @DisplayName("标记已读 R1：先校验通知可见性，再幂等写入已读记录")
    void readChecksVisibilityAndMarksRead() {
        auth(OWNER, "STUDENT");
        selectClass(CID);

        Object result = notices.read("n-1");

        // 必须先通过 VISIBLE 子查询校验该通知对当前用户可见
        verify(db).row(contains("WHERE v.id=?"), eq(OWNER), eq(CID), eq(CID), eq("n-1"));
        verify(db).run(contains("notice_reads"), eq(OWNER), eq("n-1"), eq("n-1"));
        assertEquals(Map.of("ok", true), result);
    }

    @Test
    @DisplayName("标记已读 R2：通知对当前用户不可见 → db.row 抛 404，且不写入已读")
    void readRejectsInvisibleNotice() {
        auth(OWNER, "STUDENT");
        selectClass(CID);
        when(db.row(anyString(), any(Object[].class))).thenThrow(ApiSupport.notFound());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> notices.read("hidden"));

        assertEquals(404, problem.status);
        verify(db, never()).run(anyString(), any(Object[].class));
    }

    // ─── comment()：V(G)=2（本人 / 他人） ───

    @Test
    @DisplayName("评论通知 C1：通知本人 → 不写库（避免自通知）")
    void commentSkipsSelf() {
        auth(OWNER, "STUDENT");

        notices.comment(OWNER, POST, COMMENT, false);

        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("评论通知 C2：他人收到成果评论 → 写入 COMMENT 通知")
    void commentInsertsCommentNotice() {
        auth(OWNER, "STUDENT");

        notices.comment(MODERATOR, POST, COMMENT, false);

        verify(db).run(contains("kind,post_id,comment_id"),
            anyString(), eq(MODERATOR), eq("COMMENT"), eq(POST), eq(COMMENT));
    }

    @Test
    @DisplayName("评论通知 C2b：他人收到评论回复 → 写入 REPLY 通知")
    void commentInsertsReplyNotice() {
        auth(OWNER, "STUDENT");

        notices.comment(MODERATOR, POST, COMMENT, true);

        verify(db).run(contains("kind,post_id,comment_id"),
            anyString(), eq(MODERATOR), eq("REPLY"), eq(POST), eq(COMMENT));
    }

    // ─── report()：V(G)=2（空接收人 / 有效接收人） ───

    @Test
    @DisplayName("举报结果通知 P1：接收人为空 → 不写库")
    void reportSkipsBlankRecipient() {
        auth(MODERATOR, "TEACHER");

        notices.report(null, REPORT, "理由");
        notices.report("   ", REPORT, "理由");

        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("举报结果通知 P2：写入举报处理结果与理由，重复处理则更新")
    void reportInsertsReportResult() {
        auth(MODERATOR, "TEACHER");

        notices.report(OWNER, REPORT, "相关内容已删除");

        verify(db).run(contains("'REPORT_RESULT'"),
            anyString(), eq(OWNER), eq(REPORT), eq("相关内容已删除"));
    }

    // ─── moderation()：V(G)=6（空接收人 / 空白 / 本人 / 评论 / 成果 / 无理由） ───

    @Test
    @DisplayName("下架通知 M1：接收人为 null → 不写库")
    void moderationSkipsNullRecipient() {
        auth(MODERATOR, "TEACHER");

        notices.moderation(null, false, "理由");

        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("下架通知 M2：接收人为空白 → 不写库")
    void moderationSkipsBlankRecipient() {
        auth(MODERATOR, "TEACHER");

        notices.moderation("   ", false, "理由");

        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("下架通知 M3：接收人为本人 → 不写库")
    void moderationSkipsSelf() {
        auth(MODERATOR, "TEACHER");

        notices.moderation(MODERATOR, false, "理由");

        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("下架通知 M4：下架评论 → 标题为「你的评论已被下架」")
    void moderationInsertsCommentNotice() {
        auth(MODERATOR, "TEACHER");

        notices.moderation(OWNER, true, "不当评论");

        verify(db).run(contains("'MODERATION'"),
            anyString(), eq(OWNER), eq("你的评论已被下架"), eq("不当评论"));
    }

    @Test
    @DisplayName("下架通知 M5：下架成果 → 标题为「你的成果已被下架」")
    void moderationInsertsPostNotice() {
        auth(MODERATOR, "TEACHER");

        notices.moderation(OWNER, false, "不当内容");

        verify(db).run(contains("'MODERATION'"),
            anyString(), eq(OWNER), eq("你的成果已被下架"), eq("不当内容"));
    }

    @Test
    @DisplayName("下架通知 M6：无理由 → 正文落空字符串")
    void moderationNullReasonBecomesEmptyBody() {
        auth(MODERATOR, "TEACHER");

        notices.moderation(OWNER, false, null);

        verify(db).run(contains("'MODERATION'"),
            anyString(), eq(OWNER), eq("你的成果已被下架"), eq(""));
    }

    // ─── helpers ───

    private String captureSql() {
        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), any(Object[].class));
        return sql.getValue();
    }
}
