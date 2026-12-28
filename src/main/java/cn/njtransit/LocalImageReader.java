package cn.njtransit;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Base64;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Screenshots remain in memory. No image filenames or user text enter process arguments. */
@Component
final class LocalImageReader {
    static final int MAX_BYTES=6*1024*1024;
    private final Path executable;
    private final String script;
    private final Semaphore lane=new Semaphore(1);

    LocalImageReader(@Value("${transit.ocr-enabled:true}") boolean enabled) throws IOException {
        executable=Path.of(System.getenv().getOrDefault("SystemRoot","C:\\Windows"),
                "System32","WindowsPowerShell","v1.0","powershell.exe");
        boolean supported=enabled && System.getProperty("os.name","").startsWith("Windows") && Files.isRegularFile(executable);
        if(!supported) {script=null;return;}
        try(var source=getClass().getResourceAsStream("/ocr/recognize.ps1")) {
            if(source==null)throw new FileNotFoundException("Missing OCR adapter");
            // PowerShell's -EncodedCommand requires UTF-16LE. This is a constant bundled script.
            script=Base64.getEncoder().encodeToString(new String(source.readAllBytes(),StandardCharsets.UTF_8)
                    .getBytes(StandardCharsets.UTF_16LE));
        }
    }
    boolean available(){ return script!=null; }

    static byte[] readImage(InputStream source) throws IOException {
        byte[] image=source.readNBytes(MAX_BYTES+1);
        if(image.length>MAX_BYTES)throw new IllegalArgumentException("图片不能超过 6 MB，请裁掉无关部分再试。");
        if(image.length<8 || !((image[0]&255)==137 && image[1]==80 && image[2]==78 && image[3]==71
                || (image[0]&255)==255 && (image[1]&255)==216))
            throw new IllegalArgumentException("请使用 PNG 或 JPEG 图片。");
        try(var in=new MemoryCacheImageInputStream(new ByteArrayInputStream(image))) {
            var readers=ImageIO.getImageReaders(in);
            if(!readers.hasNext())throw new IOException();
            var reader=readers.next();
            try {
                reader.setInput(in,true,true);
                int width=reader.getWidth(0),height=reader.getHeight(0);
                if(width<20 || height<20 || width>4000 || height>4000 || (long)width*height>12000000)
                    throw new IllegalArgumentException("请将图片裁剪到 4000 像素以内，且不超过 1200 万像素。");
            } finally {reader.dispose();}
        } catch(IOException bad){throw new IllegalArgumentException("图片无法读取，请重新截取车票或通知。");}
        return image;
    }

    String recognize(InputStream source) throws IOException {
        if(!available())throw new IllegalArgumentException("这台主机未启用本地截图识别，请直接粘贴文字。");
        if(!lane.tryAcquire())throw new SearchBusy();
        Process task=null;
        try {
            byte[] image=readImage(source);
            task=new ProcessBuilder(executable.toString(),"-NoLogo","-NoProfile","-NonInteractive",
                    "-WindowStyle","Hidden","-EncodedCommand",script)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            Process active=task;
            try(var workers=Executors.newVirtualThreadPerTaskExecutor()) {
                var writer=workers.submit(()->{
                    try(var out=active.getOutputStream()){out.write(image);}
                    return true;
                });
                var reader=workers.submit(()->{
                    try(var in=active.getInputStream()){return in.readNBytes(32768);}
                });
                if(!active.waitFor(20,TimeUnit.SECONDS)) {
                    active.destroyForcibly();
                    throw new IllegalArgumentException("截图识别超时，请裁剪后重试或粘贴文字。");
                }
                if(active.exitValue()==4)throw new IllegalArgumentException("缺少简体中文 OCR 语言包，请粘贴文字。");
                if(active.exitValue()!=0)throw new IllegalArgumentException("本机截图识别不可用，请粘贴文字。");
                writer.get();
                String text=new String(reader.get(), StandardCharsets.UTF_8).strip();
                if(text.isEmpty())throw new IllegalArgumentException("未识别出文字，请裁剪或手动输入。");
                if(text.length()>4000)throw new IllegalArgumentException("识别内容太长，请仅截取票面或通知。");
                return text;
            }
        } catch(InterruptedException stopped) {
            Thread.currentThread().interrupt();throw new IllegalArgumentException("截图识别已中断。");
        } catch(ExecutionException e) {
            throw new IllegalArgumentException("未能读取截图识别结果，请改为粘贴文字。");
        } finally {
            if(task!=null && task.isAlive())task.destroyForcibly();
            lane.release();
        }
    }
}
