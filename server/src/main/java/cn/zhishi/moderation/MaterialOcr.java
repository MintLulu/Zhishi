package cn.zhishi.moderation;

import cn.zhishi.social.PostImages;
import cn.zhishi.common.ApiSupport.ApiProblem;
import java.util.Set;
import java.util.Locale;
import java.util.Objects;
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

    private static final Set<String> DOCUMENTS=Set.of(
        "pdf","docx","pptx","xlsx","xls","html","htm","epub","zip","csv","json","xml","md","markdown","txt","text");
    private static final Set<String> PLAIN=Set.of("txt","text","md","markdown","csv","xml","json","html","htm");
    private static final Set<String> IMAGES=Set.of("png","jpg","jpeg","webp","bmp","gif");

    @PostMapping("/api/v1/materials/extract")
    public OcrClient.Extraction extract(@RequestParam("file") MultipartFile file,
            @RequestParam(defaultValue="AUTO") String mode, @RequestParam(defaultValue="0") int offset) {
        String filename=Objects.toString(file.getOriginalFilename(),"");
        int dot=filename.lastIndexOf('.');
        String ext=dot<0 ? "" : filename.substring(dot+1).toLowerCase(Locale.ROOT);
        if(!DOCUMENTS.contains(ext) && !IMAGES.contains(ext))
            throw new ApiProblem(415,"FORMAT_UNSUPPORTED","不支持该文件格式，请检查文件扩展名");
        if(file.isEmpty()) throw new ApiProblem(422,"CONTENT_EMPTY","文件为空，请选择有正文的文件");
        if(offset<0 || offset>500000 || !Set.of("AUTO","HANDWRITING","BOARD").contains(mode))
            throw cn.zhishi.core.Api.bad("解析模式或续读位置不合法");
        int limit=PLAIN.contains(ext) ? 1 : IMAGES.contains(ext) ? 5 : 20;
        if(file.getSize()>limit*1024L*1024)
            throw new ApiProblem(413,"UPLOAD_TOO_LARGE","文件不能超过 "+limit+" MiB");
        return client.extract(file,ext,mode,offset);
    }
}
