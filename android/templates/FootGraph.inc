    private final java.nio.ByteBuffer data;
    private final int arcStart, tileStart, tileCount, edgeStart;
    private final Map<Integer,List<Exit>> exits=new HashMap<>();
    private final BitSet isolated;
    private final AreaAccess areas=new AreaAccess();

    FootGraph(DataInputStream main) throws IOException {
        data=PhoneData.map("foot");
        if(data.getInt(0)!=0x4e4a4601)throw new IOException("步行图版本错误");
        arcStart=16+12*data.getInt(4);
        tileStart=arcStart+8*data.getInt(8);
        tileCount=data.getInt(12);
        edgeStart=tileStart+16*tileCount;
        byte[] bitmap=new byte[main.readInt()];
        main.readFully(bitmap);
        isolated=BitSet.valueOf(bitmap);
        for(int i=main.readInt();i>0;i--) {
            int id=main.readInt();
            var list=new ArrayList<Exit>();
            for(int j=main.readInt();j>0;j--)
                list.add(new Exit(PhoneData.point(main),main.readUTF(),main.readInt()));
            exits.put(id,list);
        }
    }

    private Point node(int id) { return PhoneData.point(data,16+12*id); }
    private int head(int id) { return data.getInt(24+12*id); }
    private int neighbor(int i) { return data.getInt(arcStart+8*i); }
    private int next(int i) { return data.getInt(arcStart+8*i+4); }

    private List<Edge> bucket(long key) {
        int lo=0,hi=tileCount-1;
        while(lo<=hi) {
            int mid=(lo+hi)>>>1;
            int addr=tileStart+16*mid;
            long test=data.getLong(addr);
            if(test<key)lo=mid+1;
            else if(test>key)hi=mid-1;
            else {
                int at=edgeStart+8*data.getInt(addr+8), count=data.getInt(addr+12);
                var edges=new ArrayList<Edge>(count);
                for(int i=0;i<count;i++,at+=8) {
                    int encoded=data.getInt(at);
                    edges.add(new Edge(encoded>>>2,data.getInt(at+4),encoded&3));
                }
                return edges;
            }
        }
        return Collections.emptyList();
    }
