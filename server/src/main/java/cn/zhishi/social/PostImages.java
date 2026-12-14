package cn.zhishi.social;

import static cn.zhishi.core.Api.*;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class PostImages {
    private static final int MAX_BYTES=5*1024*1024;
    private static final int MAX_PIXELS=12_000_000;
    private static final int QUOTA=150;
    private static final Set<String> FORMATS=Set.of("png","jpeg");
    private static final Semaphore DECODE_LIMIT=new Semaphore(4);
    private final Store db;

    public record Content(String mime,byte[] bytes) {}

    public PostImages(Store db) { this.db=db; }

    public static Content read(MultipartFile file) {
        if (file.isEmpty() || file.getSize()>MAX_BYTES) throw bad("图片大小无效");
        boolean acquired=false;
        try {
            acquired=DECODE_LIMIT.tryAcquire(3,TimeUnit.SECONDS);
            if (!acquired) throw new ApiProblem(429,"TOO_MANY_REQUESTS","图片处理繁忙，请稍后再试");
            try (var input=file.getInputStream(); var stream=new MemoryCacheImageInputStream(input)) {
                var readers=ImageIO.getImageReaders(stream);
                if (!readers.hasNext()) throw bad("请上传 PNG 或 JPEG 图片");
                var reader=readers.next();
                try {
                    reader.setInput(stream,true,true);
                    String format=reader.getFormatName().toLowerCase(Locale.ROOT);
                    if (!FORMATS.contains(format) || (long)reader.getWidth(0)*reader.getHeight(0)>MAX_PIXELS)
                        throw bad("图片格式或分辨率超出限制");
                    var copy=new ByteArrayOutputStream();
                    if (!ImageIO.write(reader.read(0),format,copy)) throw bad("图片无法转换");
                    if (copy.size()>MAX_BYTES) throw bad("图片处理后超过 5 MB");
                    return new Content("image/"+format,copy.toByteArray());
                } finally {
                    reader.dispose();
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ApiProblem(429,"TOO_MANY_REQUESTS","图片处理已中断，请稍后再试");
        } catch (ApiProblem ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw bad("图片无法读取");
        } finally {
            if (acquired) DECODE_LIMIT.release();
        }
    }

    public void ensureCapacity(String owner) {
        if (countActive(db,owner)>=QUOTA) throw conflict("账号图片容量已用完");
    }

    private static long countActive(Store db,String owner) {
        return db.count("""
            SELECT COUNT(*) FROM images i LEFT JOIN posts p ON p.id=i.post_id
            WHERE i.owner_id=? AND (i.post_id IS NULL OR (p.state='ACTIVE' AND p.visibility='PUBLIC'))
            """,owner);
    }

    /**
     * Call inside the caller's transaction. Withdrawn public copies are disposable.
     * Hidden copies and any previously moderated/reported copies remain audit evidence.
     */
    public static void cleanWithdrawn(Store db,String owner) {
        db.run("""
            DELETE i FROM images i JOIN posts p ON p.id=i.post_id
            WHERE i.owner_id=? AND p.owner_id=i.owner_id AND p.state='DELETED'
              AND NOT EXISTS (SELECT 1 FROM audit a WHERE a.target_id=p.id AND a.action='POST_HIDE')
              AND NOT EXISTS (SELECT 1 FROM post_reports r WHERE r.post_id=p.id)
            """,owner);
    }
    @Transactional
    public Map<String,Object> save(String owner,Content image) {
        db.row("SELECT id FROM app_user WHERE id=? AND status='ACTIVE' FOR UPDATE",owner);
        cleanWithdrawn(db,owner);
        db.run("DELETE FROM images WHERE owner_id=? AND post_id IS NULL AND created_at<CURRENT_TIMESTAMP - INTERVAL 1 DAY",owner);
        if (countActive(db,owner)>=QUOTA)
            throw conflict("账号图片容量已用完");
        String id=uuid();
        db.run("INSERT INTO images(id,owner_id,mime,data) VALUES(?,?,?,?)",id,owner,image.mime(),image.bytes());
        return Map.of("id",id);
    }
}
