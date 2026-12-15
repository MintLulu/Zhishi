package cn.zhishi.moderation;

import cn.zhishi.common.ApiSupport.ApiProblem;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicReference;

class MaterialExtractTest {
    private final OcrClient client = new OcrClient(new ObjectMapper(),"","");
    private final MaterialOcr controller = new MaterialOcr(client);

    @Test void forwardsOnlyKnownExtensionAndMode() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var requested=new AtomicReference<String>();
        try {
            server.createContext("/v1/extract", exchange->{
                try(exchange) {
                    requested.set(exchange.getRequestURI().getQuery());
                    exchange.getRequestBody().readAllBytes();
                    var data="{\"blocks\":[],\"warnings\":[],\"nextOffset\":6}".getBytes();
                    exchange.sendResponseHeaders(200,data.length);
                    exchange.getResponseBody().write(data);
                }
            });
            server.start();
            var url="http://127.0.0.1:"+server.getAddress().getPort()+"/v1/recognize";
            var api=new MaterialOcr(new OcrClient(new ObjectMapper(),url,"x".repeat(32)));
            var file=new MockMultipartFile("file","课程.PDF","application/pdf",new byte[]{1});
            assertEquals(6,api.extract(file,"BOARD",4).nextOffset());
            assertEquals("ext=pdf&mode=BOARD&offset=4",requested.get());
        } finally { server.stop(0); }
    }

    @Test void invalidInputsNeverReachParser() {
        var file = new MockMultipartFile("file","photo.jpg","image/jpeg",new byte[]{1});
        assertEquals(400,assertThrows(ApiProblem.class,()->controller.extract(file,"bad",0)).status);
        assertEquals(400,assertThrows(ApiProblem.class,()->controller.extract(file,"AUTO",-1)).status);
        var unknown = new MockMultipartFile("file","file.doc","text/plain",new byte[]{1});
        assertEquals(415,assertThrows(ApiProblem.class,()->controller.extract(unknown,"AUTO",0)).status);
        var plain = new MockMultipartFile("file","page.MD","text/plain",new byte[1024*1024+1]);
        assertEquals(413,assertThrows(ApiProblem.class,()->controller.extract(plain,"AUTO",0)).status);
        var large = new MockMultipartFile("file","image.jpg","image/jpeg",new byte[5*1024*1024+1]);
        assertEquals(413,assertThrows(ApiProblem.class,()->controller.extract(large,"AUTO",0)).status);
    }
}
