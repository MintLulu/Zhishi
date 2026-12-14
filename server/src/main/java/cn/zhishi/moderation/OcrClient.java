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

    public Result recognize(Content image) {
        if(url.isBlank() || token.length()<32) throw unavailable();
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

    private static ApiProblem busy() {
        return new ApiProblem(429,"OCR_BUSY","文字识别繁忙，请稍后重试");
    }

    private static ApiProblem unavailable() {
        return new ApiProblem(503,"OCR_UNAVAILABLE","文字识别服务暂不可用，请稍后重试");
    }
}
