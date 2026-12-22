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

    @Test void forwardsModeAndValidatesEmptyContinuationBatches() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var status=new java.util.concurrent.atomic.AtomicInteger(200);
        var requested=new AtomicReference<String>();
        var response=new AtomicReference<>("{\"blocks\":[],\"warnings\":[],\"nextOffset\":6}");
        try {
            server.createContext("/v1/extract", exchange->{
                try(exchange) {
                    requested.set(exchange.getRequestURI().getQuery());
                    exchange.getRequestBody().readAllBytes();
                    var data=response.get().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(status.get(),data.length);
                    exchange.getResponseBody().write(data);
                }
            });
            server.start();
            var url="http://127.0.0.1:"+server.getAddress().getPort()+"/v1/recognize";
            var api=new MaterialOcr(new OcrClient(new ObjectMapper(),url,"x".repeat(32)));
            var file=new MockMultipartFile("file","课程.PDF","application/pdf",new byte[]{1});
            assertEquals(6,api.extract(file,"BOARD",4).nextOffset());
            assertEquals("ext=pdf&mode=BOARD&offset=4",requested.get());
            assertEquals(503,assertThrows(ApiProblem.class,()->api.extract(file,"BOARD",6)).status);

            response.set("{\"blocks\":[],\"warnings\":[\"图片损坏\"],\"nextOffset\":null}");
            var last=api.extract(file,"BOARD",6);
            assertTrue(last.blocks().isEmpty());
            assertNull(last.nextOffset());
            assertEquals(java.util.List.of("图片损坏"),last.warnings());
            assertEquals(503,assertThrows(ApiProblem.class,()->api.extract(file,"BOARD",0)).status);
            response.set("{\"blocks\":[],\"warnings\":[],\"nextOffset\":null}");
            assertEquals(503,assertThrows(ApiProblem.class,()->api.extract(file,"BOARD",6)).status);
            status.set(422);
            for (String code : java.util.List.of("CONTENT_EMPTY","OCR_EMPTY","FILE_ENCRYPTED","FILE_INVALID","PDF_PAGE_LIMIT","EXTRACT_LIMIT")) {
                response.set(new ObjectMapper().writeValueAsString(java.util.Map.of("detail",code)));
                assertEquals(code,assertThrows(ApiProblem.class,()->api.extract(file,"AUTO",0)).code);
            }
            status.set(503);
            assertEquals("OCR_UNAVAILABLE",assertThrows(ApiProblem.class,()->api.extract(file,"AUTO",0)).code);
        } finally { server.stop(0); }
    }

    @Test void preservesContinuationAndBoundaryWhitespaceInJson() throws Exception {
        var mapper=new ObjectMapper();
        var input="""
            {"blocks":[{"source":"正文","kind":"TEXT","text":"末尾 ","continuation":false},
                       {"source":"正文","kind":"TEXT","text":" 续段","continuation":true},
                       {"source":"正文","kind":"TEXT","text":"旧版"}],"warnings":[],"nextOffset":null}
            """;
        var parsed=mapper.readValue(input,OcrClient.Extraction.class);
        var blocks=mapper.valueToTree(parsed).get("blocks");
        assertEquals(Boolean.FALSE,blocks.get(0).get("continuation").asBoolean(true));
        assertEquals(Boolean.TRUE,blocks.get(1).get("continuation").asBoolean(false));
        assertEquals("末尾  续段",blocks.get(0).get("text").asText()+blocks.get(1).get("text").asText());
        assertNull(parsed.blocks().get(2).continuation());
    }

    @Test void invalidInputsNeverReachParser() {
        var file = new MockMultipartFile("file","photo.jpg","image/jpeg",new byte[]{1});
        assertEquals(400,assertThrows(ApiProblem.class,()->controller.extract(file,"bad",0)).status);
        assertEquals(400,assertThrows(ApiProblem.class,()->controller.extract(file,"AUTO",-1)).status);
        var empty = new MockMultipartFile("file","blank.txt","text/plain",new byte[0]);
        assertEquals("CONTENT_EMPTY",assertThrows(ApiProblem.class,()->controller.extract(empty,"AUTO",0)).code);
        var unknown = new MockMultipartFile("file","file.doc","text/plain",new byte[]{1});
        assertEquals(415,assertThrows(ApiProblem.class,()->controller.extract(unknown,"AUTO",0)).status);
        var plain = new MockMultipartFile("file","page.MD","text/plain",new byte[1024*1024+1]);
        assertEquals(413,assertThrows(ApiProblem.class,()->controller.extract(plain,"AUTO",0)).status);
        var large = new MockMultipartFile("file","image.jpg","image/jpeg",new byte[5*1024*1024+1]);
        assertEquals(413,assertThrows(ApiProblem.class,()->controller.extract(large,"AUTO",0)).status);
    }
}
