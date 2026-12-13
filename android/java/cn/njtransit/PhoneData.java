package cn.njtransit;

import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.util.*;
import java.util.zip.GZIPInputStream;
import static cn.njtransit.Model.Point;

/** Files in this module are Android and JVM-test compatible. Raw graph bytes never go on the heap. */
final class PhoneData {
    interface Assets { InputStream open(String name) throws IOException; }
    private static Assets assets;
    private static File root;

    static void install(Assets source, File dir) throws IOException {
        assets=source;
        root=dir;
        if(!root.isDirectory() && !root.mkdirs())throw new IOException("无法建立应用数据目录");
    }
    static InputStream open(String path) throws IOException {
        return assets.open(path.startsWith("/")?path.substring(1):path);
    }
    static DataInputStream input(String name) throws IOException {
        return new DataInputStream(new BufferedInputStream(new GZIPInputStream(
                open("pack/"+name+".gz"),65536),65536));
    }

    // Versioned private files; unzip into a temporary file before publishing the complete map.
    static ByteBuffer map(String name) throws IOException {
        File file=new File(root,name+".bin");
        if(!file.exists()) {
            File temp=File.createTempFile(name,".part",root);
            try {
                try(var in=input(name); var out=new FileOutputStream(temp)) {
                    byte[] buf=new byte[131072];
                    for(int n;(n=in.read(buf))>=0;)out.write(buf,0,n);
                    out.getFD().sync();
                }
                if(!temp.renameTo(file))throw new IOException("无法保存路网索引");
            } finally { if(temp.exists())temp.delete(); }
        }
        try(var in=new FileInputStream(file)) {
            FileChannel ch=in.getChannel();
            return ch.map(FileChannel.MapMode.READ_ONLY,0,ch.size()).order(ByteOrder.BIG_ENDIAN);
        }
    }

    static int[] ints(DataInputStream in) throws IOException {
        int[] arr=new int[in.readInt()];
        for(int i=0;i<arr.length;i++) arr[i]=in.readInt();
        return arr;
    }
    static Point point(DataInputStream in) throws IOException {
        return new Point(in.readInt()/1e6,in.readInt()/1e6);
    }
    static Point point(ByteBuffer buf,int at) {
        return new Point(buf.getInt(at)/1e6,buf.getInt(at+4)/1e6);
    }
    static List<Point> path(DataInputStream in,ByteBuffer map) throws IOException {
        return new PathView(map,in.readInt(),in.readInt());
    }
    private static final class PathView extends AbstractList<Point> implements RandomAccess {
        private final ByteBuffer map;
        private final int start,size;
        PathView(ByteBuffer map,int start,int size) {
            this.map=map; this.start=start; this.size=size;
        }
        public int size(){ return size; }
        public Point get(int i) {
            if(i<0 || i>=size)throw new IndexOutOfBoundsException();
            return point(map,start+8*i);
        }
        public List<Point> subList(int from,int to) {
            if(from<0 || to>size || from>to)throw new IndexOutOfBoundsException();
            return new PathView(map,start+8*from,to-from);
        }
    }
}
