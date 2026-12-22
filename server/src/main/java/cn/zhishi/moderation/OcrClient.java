package cn.zhishi.moderation;

import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.social.PostImages.Content;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public final class OcrClient {
    private final HttpClient http=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(2)).build();
    private final Semaphore slot=new Semaphore(1);
    private final ObjectMapper json;
    private final String url;
    private final String token;

    public record Result(String text,int lines,double confidence,List<Integer> reviewLines) {
        // Older OCR installations only return the lowest score, without line positions.
        boolean valid() {
            if(text==null || text.isBlank() || text.length()>64000 || lines<1
                    || !(confidence>0 && confidence<=1)) return false;
            if(reviewLines==null) return true;
            if(lines!=text.lines().count()) return false;
            int previous=0;
            for(Integer line:reviewLines) {
                if(line==null || line<=previous || line>lines) return false;
                previous=line;
            }
            return true;
        }
    }

    public OcrClient(ObjectMapper json,@Value("${OCR_URL:}") String url,@Value("${OCR_TOKEN:}") String token) {
        this.json=json;
        this.url=url;
        this.token=token;
    }

    public boolean configured() { return !url.isBlank() && token.length()>=32; }

    public Result recognize(Content image) {
        if(!configured()) throw unavailable();
        if(!slot.tryAcquire()) throw busy();
        try {
            var request=HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization","Bearer "+token)
                .header("Content-Type",image.mime())
                .POST(HttpRequest.BodyPublishers.ofByteArray(image.bytes())).build();
            var response=http.send(request,info->{
                long size=info.headers().firstValueAsLong("Content-Length").orElse(-1);
                return size>0 && size<=256_000 ? HttpResponse.BodySubscribers.ofByteArray()
                    : HttpResponse.BodySubscribers.replacing(new byte[0]);
            });
            if(response.statusCode()==429) throw busy();
            if(response.statusCode()==422)
                throw new ApiProblem(422,"OCR_EMPTY","未识别到可用文字，请换用清晰的文字图片");
            if(response.statusCode()!=200) throw unavailable();
            var result=json.readValue(response.body(),Result.class);
            if(result==null || !result.valid()) throw unavailable();
            return result;
        } catch(InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch(IOException | IllegalArgumentException ex) {
            throw unavailable();
        } finally {
            slot.release();
        }
    }

    public record Block(String source, String kind, String text, List<Integer> reviewLines, Double confidence,
                        Boolean continuation) {}
    public record Extraction(List<Block> blocks, List<String> warnings, Integer nextOffset) {}

    public Extraction extract(org.springframework.web.multipart.MultipartFile file, String ext,
                              String mode, int offset) {
        if(!configured()) throw unavailable();
        if(!slot.tryAcquire()) throw busy();
        try {
            URI endpoint=URI.create(url).resolve("extract?ext="+ext+"&mode="+mode+"&offset="+offset);
            var request=HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(35))
                .header("Authorization","Bearer "+token)
                .header("Content-Type","application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(file.getBytes())).build();
            var response=http.send(request,info->{
                long size=info.headers().firstValueAsLong("Content-Length").orElse(-1);
                return size>0 && size<=1_000_000 ? HttpResponse.BodySubscribers.ofByteArray()
                    : HttpResponse.BodySubscribers.replacing(new byte[0]);
            });
            if(response.statusCode()==429) throw busy();
            if(response.statusCode()==422) throw extractionError(response.body());
            if(response.statusCode()!=200) throw unavailable();
            var result=json.readValue(response.body(),Extraction.class);
            if(result==null || result.blocks()==null || result.warnings()==null
                    || result.nextOffset()!=null && result.nextOffset()<=offset) throw unavailable();
            // A resumed batch can end with only unreadable images. Return the warning to the caller.
            if(result.blocks().isEmpty() && result.nextOffset()==null
                    && (offset==0 || result.warnings().stream().noneMatch(w -> w!=null && !w.isBlank()))) {
                throw unavailable();
            }
            return result;
        } catch(InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch(IOException | IllegalArgumentException ex) {
            throw unavailable();
        } finally {
            slot.release();
        }
    }

    // Only expose known parser outcomes, never raw service diagnostics.
    private ApiProblem extractionError(byte[] body) {
        String code;
        try {
            code=json.readTree(body).path("detail").asText("");
        } catch(IOException ex) {
            code="";
        }
        return switch(code) {
            case "CONTENT_EMPTY" -> new ApiProblem(422,code,"内容为空，未找到正文。请检查文件后重试");
            case "OCR_EMPTY" -> new ApiProblem(422,code,"图片或扫描页未识别出文字，请换用清晰图片或手动输入正文");
            case "FILE_ENCRYPTED" -> new ApiProblem(422,code,"文件已加密，请上传解密后的副本");
            case "FILE_INVALID" -> new ApiProblem(422,code,"文件内容无法读取，请检查格式和扩展名是否一致，或重新导出文件");
            case "PDF_PAGE_LIMIT" -> new ApiProblem(422,code,"PDF 超过 500 页，请拆分后分次上传");
            case "EXTRACT_LIMIT" -> new ApiProblem(422,code,"内容超出解析资源限制，请拆分文档或降低图片分辨率");
            default -> new ApiProblem(422,"EXTRACT_FAILED","文件解析失败，请重新导出文件或手动输入正文");
        };
    }

    private static ApiProblem busy() {
        return new ApiProblem(429,"OCR_BUSY","文字识别繁忙，请稍后重试");
    }

    private static ApiProblem unavailable() {
        return new ApiProblem(503,"OCR_UNAVAILABLE","OCR 文字识别服务暂不可用，请稍后重试");
    }
}
