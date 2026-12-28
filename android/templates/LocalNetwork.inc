    private final Set<Integer> coachStops=new HashSet<>();

    LocalNetwork() throws IOException {
        var shapes=PhoneData.map("shapes");
        try(var in=PhoneData.input("network")) {
            if(in.readInt()!=0x4e4a5401)throw new IOException("公交图版本错误");
            int stopCount=in.readInt();
            for(int id=0;id<stopCount;id++) {
                var name=in.readUTF();
                var packed=PhoneData.point(in);
                boolean isMetro=in.readBoolean();
                if(in.readBoolean())coachStops.add(id);
                var rail=in.readUTF();
                // Rail endpoints also occur in the exact online timetable geometry.
                var point=rail.isEmpty()?packed:RailStation.ALL.get(rail).point();
                stops.add(new Stop(name,point));
                grid.computeIfAbsent(cell(x(point),y(point)),key->new ArrayList<>()).add(id);
                if(isMetro)metro.put(point,id);
                var links=new ArrayList<Link>();
                if(!rail.isEmpty()) {
                    railIds.put(rail,id);
                    stations.put(id,Objects.requireNonNull(RailStation.ALL.get(rail)));
                    railPoints.put(point,id);
                    for(int i=in.readInt();i>0;i--)links.add(new Link(in.readInt(),in.readInt()));
                }
                changes.add(links);
            }
            for(int i=in.readInt();i>0;i--) {
                lines.add(new Line(in.readUTF(),in.readUTF(),Mode.valueOf(in.readUTF()),in.readUTF(),in.readUTF(),
                        PhoneData.ints(in),PhoneData.ints(in),PhoneData.ints(in),
                        new Trace(PhoneData.path(in,shapes),PhoneData.ints(in),PhoneData.ints(in))));
            }
            for(int id=0;id<stopCount;id++) {
                int count=in.readInt();
                var paths=new ArrayList<WalkLink>(count);
                for(int i=0;i<count;i++) {
                    int to=in.readInt(), seconds=in.readInt(), meters=in.readInt();
                    boolean schematic=in.readBoolean();
                    var path=PhoneData.path(in,shapes);
                    var portals=new ArrayList<Portal>();
                    for(int j=in.readInt();j>0;j--) {
                        portals.add(new Portal(PhoneData.point(in),in.readUTF(),in.readUTF(),in.readInt()));
                    }
                    var leg=new Leg(Mode.WALK,"步行",stops.get(id).name,stops.get(to).name,"",seconds,
                            meters,0,"","",path,schematic,portals);
                    paths.add(new WalkLink(to,leg));
                }
                transfers.put(id,paths);
            }
            foot=new FootGraph(in);
            if(in.read()!=-1)throw new IOException("线网数据格式不匹配");
        }
        linesAt=indexLines();
        transferOrigins=indexTransfers();
        places=new PlaceIndex(stops,metro.keySet(),id->Arrays.stream(linesAt[id])
                .mapToObj(i->Region.bare(lines.get(i).name)).min(String::compareTo).orElse("站点"));
    }
