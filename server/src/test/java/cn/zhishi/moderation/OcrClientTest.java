package cn.zhishi.moderation;

import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.social.PostImages.Content;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OcrClientTest {
    private final Content sample=new Content("image/png",new byte[]{1,2,3});

    @Test void acceptsLegacyAndValidatesLineNumbers() throws Exception {
        var mapper=new ObjectMapper();
        var old=mapper.readValue("{\"text\":\"example\",\"lines\":1,\"confidence\":0.7}",OcrClient.Result.class);
        assertTrue(old.valid());
        assertNull(old.reviewLines());
        assertTrue(new OcrClient.Result("课件\nnotes",2,0.71,java.util.List.of(2)).valid());
        assertFalse(new OcrClient.Result("课件",1,0.7,java.util.List.of(0)).valid());
        assertFalse(new OcrClient.Result("课件",1,0.7,java.util.List.of(2)).valid());
        assertFalse(new OcrClient.Result("课件",1,0.7,java.util.List.of(1,1)).valid());
        assertFalse(new OcrClient.Result("课件",2,0.7,java.util.List.of()).valid());
    }

    @Test void unconfiguredIsNotClean() {
        var client=new OcrClient(new ObjectMapper(),"","");
        assertEquals(503,assertThrows(ApiProblem.class,()->client.recognize(sample)).status);
    }

    @Test void invalidAndUnavailableResponsesFailClosed() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        try {
            server.createContext("/", request->{
                int status=Integer.parseInt(request.getRequestURI().getPath().substring(1));
                try(request) {
                    request.getRequestBody().readAllBytes();
                    byte[] data="{}".getBytes(StandardCharsets.UTF_8);
                    request.sendResponseHeaders(status,data.length);
                    request.getResponseBody().write(data);
                }
            });
            server.start();
            for(int status:new int[]{200,401,422,429,500}) {
                String url="http://127.0.0.1:"+server.getAddress().getPort()+"/"+status;
                var client=new OcrClient(new ObjectMapper(),url,"x".repeat(32));
                assertEquals(status==422 || status==429 ? status : 503,
                    assertThrows(ApiProblem.class,()->client.recognize(sample)).status);
            }
        } finally { server.stop(0); }
    }
}
