package cn.zhishi.moderation;

import cn.zhishi.social.PostImages;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
public class MaterialOcr {
    private final OcrClient client;

    public MaterialOcr(OcrClient client) { this.client=client; }

    @PostMapping("/api/v1/materials/ocr")
    public OcrClient.Result recognize(@RequestParam("file") MultipartFile file) {
        return client.recognize(PostImages.read(file));
    }
}
