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
import org.springframework.scheduling.annotation.Scheduled;
import cn.zhishi.moderation.OcrClient;
import cn.zhishi.moderation.SensitiveWords;
import org.springframework.transaction.support.TransactionTemplate;
import java.awt.image.BufferedImage;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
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

    private final OcrClient ocr;
    private final SensitiveWords words;
    private final TransactionTemplate tx;

    public PostImages(Store db,OcrClient ocr,SensitiveWords words,TransactionTemplate tx) {
        this.db=db;
        this.ocr=ocr;
        this.words=words;
        this.tx=tx;
    }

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
                    var decoded=reader.read(0);
                    if(decoded.getColorModel().hasAlpha()) {
                        var flat=new BufferedImage(decoded.getWidth(),decoded.getHeight(),BufferedImage.TYPE_INT_RGB);
                        var graphics=flat.createGraphics();
                        try { graphics.drawImage(decoded,0,0,java.awt.Color.WHITE,null); }
                        finally { graphics.dispose(); }
                        decoded=flat;
                    }
                    if (!ImageIO.write(decoded,format,copy)) throw bad("图片无法转换");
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
        // Retained moderation evidence consumes the same finite quota as active uploads.
        // BLOCKED rows contain no usable image payload and may be retried without charging quota.
        return db.count("SELECT COUNT(*) FROM images WHERE owner_id=? AND scan_state<>'BLOCKED'",owner);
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
    private record Ticket(String id,String state,String attempt) {}

    // Serialize reservations per owner. Never hold a row lock during inference.
    private Ticket reserve(String owner,String hash,String mime) {
        db.row("SELECT id FROM app_user WHERE id=? AND status='ACTIVE' FOR UPDATE",owner);
        cleanWithdrawn(db,owner);
        db.run("DELETE FROM images WHERE owner_id=? AND post_id IS NULL AND created_at<CURRENT_TIMESTAMP - INTERVAL 1 DAY",owner);
        var prior=db.find("""
            SELECT id,scan_state,IF(scan_time>CURRENT_TIMESTAMP(3)-INTERVAL 45 SECOND,1,0) AS recent
            FROM images WHERE owner_id=? AND content_hash=? AND post_id IS NULL FOR UPDATE
            """,owner,hash);
        String attempt=uuid();
        String id;
        if(prior.isPresent()) {
            var row=prior.get();
            id=(String)row.get("id");
            String state=(String)row.get("scan_state");
            if("CLEAN".equals(state) || "BLURRED".equals(state)) return new Ticket(id,state,null);
            if("PENDING".equals(state) && ((Number)row.get("recent")).intValue()==1)
                throw conflict("图片正在检测，请稍后重试");
            db.run("UPDATE images SET scan_state='PENDING',scan_attempt=?,scan_time=NOW(3),scan_reason=NULL WHERE id=?",attempt,id);
        } else {
            ensureCapacity(owner);
            id=uuid();
            db.run("""
                INSERT INTO images(id,owner_id,mime,data,content_hash,scan_attempt,scan_time)
                VALUES(?,?,?,X'',?,?,NOW(3))
                """,id,owner,mime,hash,attempt);
        }
        return new Ticket(id,"PENDING",attempt);
    }

    public Map<String,Object> save(String owner,Content image) {
        String hash;
        try {
            hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(image.bytes()));
        } catch(NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
        var ticket=tx.execute(status->reserve(owner,hash,image.mime()));
        if(ticket.attempt()==null) return Map.of("id",ticket.id(),"scanState",ticket.state());
        return scan(owner,image,ticket,false);
    }

    // New uploads always have a content hash. Only V11 legacy rows lack one.
    // Claim one row without holding a transaction across OCR; reclaim after a crash.
    @Scheduled(fixedDelayString="${app.legacy-image-delay-ms:15000}",initialDelay=30000)
    public void rescanLegacyImage() {
        if(!ocr.configured()) return;
        var next=db.find("""
            SELECT id,owner_id FROM images
            WHERE content_hash IS NULL AND scan_state='PENDING'
              AND (scan_time IS NULL OR scan_time < NOW(3) - INTERVAL 2 MINUTE)
            ORDER BY created_at,id LIMIT 1
            """);
        if(next.isEmpty()) return;
        var row=next.get();
        String id=(String)row.get("id"), owner=(String)row.get("owner_id"), attempt=uuid();
        int claimed=db.run("""
            UPDATE images SET scan_attempt=?,scan_time=NOW(3)
            WHERE id=? AND content_hash IS NULL AND scan_state='PENDING'
              AND (scan_time IS NULL OR scan_time < NOW(3) - INTERVAL 2 MINUTE)
            """,attempt,id);
        if(claimed==0) return;
        var claimedRow=db.find("SELECT mime,data FROM images WHERE id=? AND scan_attempt=? AND scan_state='PENDING'",id,attempt);
        if(claimedRow.isEmpty()) return;
        var image=new Content((String)claimedRow.get().get("mime"),(byte[])claimedRow.get().get("data"));
        try {
            scan(owner,image,new Ticket(id,"PENDING",attempt),true);
        } catch(ApiProblem ex) {
            // Persisted by scan(); never log the image or recognition text.
        }
    }

    private Map<String,Object> scan(String owner,Content image,Ticket ticket,boolean legacy) {
        try {
            var result=ocr.recognize(image);
            boolean hit=!words.mask(result.text()).equals(result.text());
            if(!hit && result.confidence()<0.65)
                throw new ApiProblem(422,"OCR_UNCERTAIN","图片文字不够清晰，请更换图片");
            String state=hit?"BLURRED":"CLEAN";
            byte[] safe=hit ? blur(image) : image.bytes();
            int changed=db.run("""
                UPDATE images SET data=?,scan_state=?,scan_time=NOW(3),scan_reason=?,scan_attempt=NULL
                WHERE id=? AND owner_id=? AND scan_attempt=? AND scan_state='PENDING'
                """,safe,state,hit?"WORD_MATCH":"NO_MATCH",ticket.id(),owner,ticket.attempt());
            if(changed!=1) throw conflict("图片检测已过期，请重新上传");
            return Map.of("id",ticket.id(),"scanState",state);
        } catch(RuntimeException ex) {
            if (legacy && ex instanceof ApiProblem problem && (problem.status==429 || problem.status==503)) {
                db.run("""
                    UPDATE images SET scan_attempt=NULL,scan_time=NOW(3),scan_reason='RETRY'
                    WHERE id=? AND scan_attempt=? AND content_hash IS NULL AND scan_state='PENDING'
                    """,ticket.id(),ticket.attempt());
                throw ex;
            }
            db.run("""
                UPDATE images SET scan_state='BLOCKED',scan_time=NOW(3),scan_reason='SCAN_FAILED',scan_attempt=NULL
                WHERE id=? AND scan_attempt=?
                """,ticket.id(),ticket.attempt());
            throw ex;
        }
    }

    // Downsample the whole frame before bilinear enlargement. Never export source pixels.
    static byte[] blur(Content image) {
        try {
            var source=ImageIO.read(new java.io.ByteArrayInputStream(image.bytes()));
            int w=source.getWidth(), h=source.getHeight();
            var tiny=source.getScaledInstance(Math.min(5,w),Math.min(5,h),java.awt.Image.SCALE_AREA_AVERAGING);
            var target=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
            var g=target.createGraphics();
            try {
                g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(tiny,0,0,w,h,null);
            } finally { g.dispose(); }
            var out=new ByteArrayOutputStream();
            if(!ImageIO.write(target,image.mime().equals("image/png")?"png":"jpeg",out) || out.size()>MAX_BYTES)
                throw bad("图片模糊处理失败");
            return out.toByteArray();
        } catch(IOException ex) {
            throw bad("图片模糊处理失败");
        }
    }
}
