package cn.zhishi.learning;

import cn.zhishi.ai.AiRequestLimit;
import cn.zhishi.ai.DifyWorkflow;
import cn.zhishi.common.Store;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExamSessionsAccessTest {
    private final Store db = mock(Store.class);
    private final Materials materials = mock(Materials.class);
    private final Reviews reviews = mock(Reviews.class);
    private final DifyWorkflow workflow = mock(DifyWorkflow.class);
    private final AiRequestLimit limits = new AiRequestLimit(10);
    private final TransactionTemplate tx = mock(TransactionTemplate.class);
    private final ExamSessions sessions = new ExamSessions(db, materials, reviews, workflow, limits, tx, new ObjectMapper());

    @Test
    void defaultAccessUsesAuthorizedClassPreferenceWhenNoPersonalSourceIsChosen() {
        var expected = new DifyWorkflow.BusinessAccess("owner", "class-one", "gen", true, false);
        when(workflow.assessmentSources("owner", "session-one", true)).thenReturn(Map.of(
            "source", "CLASS", "classId", "class-one", "enabled", true, "classConsent", "ticket"));
        when(workflow.explicitAccess("owner", "CLASS", "class-one", "session-one", "ticket")).thenReturn(expected);

        assertSame(expected, sessions.defaultAccess("owner", "session-one", ""));
        verify(workflow).explicitAccess("owner", "CLASS", "class-one", "session-one", "ticket");
        verify(workflow, never()).businessAccess(anyString(), any(), anyString(), anyString());
    }

    @Test
    void defaultAccessFallsBackToExistingPersonalResolutionWhenNoEnabledClassTicket() {
        var expected = new DifyWorkflow.BusinessAccess("owner", null, "gen", false, false);
        when(workflow.assessmentSources("owner", "session-one", true)).thenReturn(Map.of(
            "source", "CLASS", "classId", "class-one", "enabled", false));
        when(workflow.businessAccess("owner", null, "session-one", "")).thenReturn(expected);

        assertSame(expected, sessions.defaultAccess("owner", "session-one", ""));
        verify(workflow, never()).explicitAccess(anyString(), anyString(), any(), anyString(), anyString());
    }
}
