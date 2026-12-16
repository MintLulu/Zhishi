package cn.zhishi.social;

import java.awt.image.BufferedImage;
import java.io.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ImageBlurTest {
    @Test void removesHighContrastDetailAcrossWholeFrame() throws Exception {
        var image=new BufferedImage(500,120,BufferedImage.TYPE_INT_RGB);
        for(int y=0;y<120;y++)
            for(int x=0;x<500;x++) image.setRGB(x,y,x%2==0?0:0xffffff);
        var bytes=new ByteArrayOutputStream();
        ImageIO.write(image,"png",bytes);
        byte[] blurred=PostImages.blur(new PostImages.Content("image/png",bytes.toByteArray()));
        var result=ImageIO.read(new ByteArrayInputStream(blurred));
        assertEquals(500,result.getWidth());
        assertEquals(120,result.getHeight());
        for(int y:new int[]{0,60,119}) for(int x:new int[]{0,1,250,498,499})
            assertEquals(128,result.getRGB(x,y)&255,2);
    }
}
