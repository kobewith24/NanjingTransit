package cn.njtransit;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import javax.imageio.ImageIO;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

class LocalImageReaderTest {
    static byte[] png(String... lines) throws IOException {
        var image=new BufferedImage(1060,80+lines.length*80,BufferedImage.TYPE_INT_RGB);
        var g=image.createGraphics();
        g.setColor(Color.WHITE);g.fillRect(0,0,image.getWidth(),image.getHeight());
        g.setColor(Color.BLACK);g.setFont(new Font("Microsoft YaHei",Font.PLAIN,41));
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        for(int i=0;i<lines.length;i++)g.drawString(lines[i],38,75+80*i);
        g.dispose();
        var buffer=new ByteArrayOutputStream();
        ImageIO.write(image,"png",buffer);return buffer.toByteArray();
    }
    @Test void invalidAndOversizeImagesNeverReachTheAdapter() throws Exception {
        assertThrows(IllegalArgumentException.class,()->LocalImageReader.readImage(new ByteArrayInputStream(new byte[10])));
        assertThrows(IllegalArgumentException.class,()->LocalImageReader.readImage(new ByteArrayInputStream(new byte[LocalImageReader.MAX_BYTES+1])));
        var image=png("demo");
        assertArrayEquals(image,LocalImageReader.readImage(new ByteArrayInputStream(image)));
        assertFalse(new LocalImageReader(false).available());
    }
    @Test @EnabledIfSystemProperty(named="transit.ocr-test",matches="true")
    void readSyntheticTicketWithNativeWindowsEngine()throws Exception {
        byte[] sample=png("2026年12月14日   16:45 开", "扬州站   C3868   南京站", "到达时间  17:35");
        var reader=new LocalImageReader(true);
        assertTrue(reader.available());
        String result=reader.recognize(new ByteArrayInputStream(sample)).replaceAll("\\s","");
        System.out.println("OCR test: "+result);
        assertTrue(result.contains("扬州") && result.contains("南京") && result.contains("3868"));
    }
}
