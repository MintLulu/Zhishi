package cn.zhishi.social;

import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import cn.zhishi.moderation.OcrClient;
import cn.zhishi.moderation.SensitiveWords;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;

class LegacyImageReviewTest {
    private final Store db=mock(Store.class);
    private final OcrClient ocr=mock(OcrClient.class,withSettings().mockMaker(org.mockito.MockMakers.INLINE));
    private final PostImages images=new PostImages(db,ocr,new SensitiveWords(List.of("刷单返现")),null);

    @BeforeEach void pending() {
        when(ocr.configured()).thenReturn(true);
        when(db.find(anyString())).thenReturn(Optional.of(Map.of("id","old", "owner_id","user")));
        when(db.find(contains("SELECT mime,data"),eq("old"),anyString())).thenReturn(
            Optional.of(Map.of("mime","image/png", "data",new byte[]{1})));
    }

    @Test void lostClaimDoesNotCallOcr() {
        images.rescanLegacyImage();
        verify(ocr,never()).recognize(any());
    }

    @Test void cleanResultRestoresTheClaimedImage() {
        when(db.run(contains("SET scan_attempt=?"),anyString(),eq("old"))).thenReturn(1);
        when(ocr.recognize(any())).thenReturn(new OcrClient.Result("hello",1,0.95,List.of()));
        when(db.run(contains("SET data="),any(Object[].class))).thenReturn(1);
        images.rescanLegacyImage();
        verify(db).run(contains("SET data="),eq(new byte[]{1}),eq("CLEAN"),eq("NO_MATCH"),
            eq("old"),eq("user"),anyString());
    }

    @Test void temporarilyUnavailableDefersWithoutPublishing() {
        when(db.run(contains("SET scan_attempt=?"),anyString(),eq("old"))).thenReturn(1);
        when(ocr.recognize(any())).thenThrow(new ApiProblem(503,"OCR_UNAVAILABLE","offline"));
        images.rescanLegacyImage();
        verify(db).run(contains("scan_reason='RETRY'"),eq("old"),anyString());
        verify(db,never()).run(contains("SET data="),any(Object[].class));
    }

    @Test void unreadableImageRemainsHidden() {
        when(db.run(contains("SET scan_attempt=?"),anyString(),eq("old"))).thenReturn(1);
        when(ocr.recognize(any())).thenThrow(new ApiProblem(422,"OCR_EMPTY","empty"));
        images.rescanLegacyImage();
        verify(db).run(contains("scan_state='BLOCKED'"),eq("old"),anyString());
    }
}
