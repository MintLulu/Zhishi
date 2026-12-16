package cn.zhishi.common;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class StudentClientTest {
    @ParameterizedTest
    @CsvSource({
        "Mozilla/5.0 (Android; wv) ZhishiStudent/1.0.0 (AndroidWebView),android",
        "Mozilla/5.0 (Android; wv),web",
        ",web"
    })
    void identifiesClientForDownstreamHandlers(String agent, String expected) throws Exception {
        var request = new MockHttpServletRequest();
        if (agent != null) request.addHeader("User-Agent", agent);
        new RequestIdFilter().doFilter(request, new MockHttpServletResponse(),
            (req, res) -> assertEquals(expected, req.getAttribute("zhishi.client")));
    }
}
