"""Generate Android 8 compatible copies of shared routing code, with explicit
adapters for storage, HTTP and desktop-only Spring wiring. Fail on source drift."""
import re
from pack_data import HERE, OUT, SHARED

GENERATED = OUT / "shared/cn/njtransit"
NAMES = """AreaAccess BorderBus CoachCalendar Coaches Feeds FootGraph Forecast History
HubTime LiveQuery LocalNetwork MetroTimetable Model NingmaExpress ObservationStore PlaceIndex Planner
RailGeometry RailService RailStation RailTimetable Region RoadProfile ServiceNotices
Taxi TaxiRoads TransitService TravelDay""".split()


def block(src, start, stop, replacement=""):
    a=src.index(start)
    b=src.index(stop,a+len(start))
    return src[:a]+replacement+'\n'+src[b:]


def template(name):
    return (HERE / "templates" / (name+".inc")).read_text(encoding="utf-8")


def adapt(name,s):
    if name=="LocalNetwork":
        s=block(s,"    LocalNetwork(ObjectMapper", "    record MapStop", template(name))
        s=block(s,"    private List<WalkLink> transfers(", "    List<Candidate> routes(",
                "    private List<WalkLink> transfers(int id) { return transfers.get(id); }")
        s=s.replace("new java.util.concurrent.ConcurrentHashMap<>()","new HashMap<>()")
        s=s.replace("changes.get(sourceStop)","transfers.get(sourceStop)")
    if name=="FootGraph":
        s=block(s,"    private final Point[] nodes;", "    static double distance(",template(name))
        s=s.replace("tiles.getOrDefault(tile(p,i,j),List.of())","bucket(tile(p,i,j))")
        s=re.sub(r'\b(nodes|next|head|neighbor)\[([\w.]+)\]',lambda m:
                 ('node' if m[1]=='nodes' else m[1])+'('+m[2]+')',s)
    if name in ("AreaAccess","Region"):
        s=s.replace("import java.awt.geom.Path2D;","")
        s=s.replace("Path2D.Double(Path2D.WIND_EVEN_ODD)","Boundary()").replace("Path2D.Double()","Boundary()")
        s=s.replace("Path2D","Boundary").replace("boundary.getCurrentPoint()==null","!boundary.started()")
    if name=="HubTime":
        s=s.replace("BufferedReader reader(String table) {","BufferedReader reader(String table) throws IOException {")
    if name=="Coaches":
        s=s.replace("new ObjectMapper().readValue(in,Service[].class)","Compat.coaches(in)")
    if name=="Feeds":
        s=block(s,"    private final Amap amap;", "    List<Instant> arrivals(",
                "    Feeds(Remote remote){this.remote=remote;}")
        s=s[:s.index('    // Sample the middle')]+'}\n'
        s=s.replace(r'\\p{IsHan}',r'\\p{Han}')
    if name=="History":
        s=block(s,"    private static final org.slf4j.Logger", "    record Sample")
        s=block(s,"    private final ThreadPoolExecutor queue=", "    private final ObservationStore store;")
        s=block(s,"    private final MeterRegistry metrics;", "        try {\n            store.restore", """    private final Clock clock;
    private LocalDate lastCleanup;
    History(ObservationStore store, Clock clock) {
        this.store=store;
        this.clock=clock;""")
        s=block(s,"    void submit(List<Sample> batch)", "    void record(Sample sample)",
                "    void submit(List<Sample> batch) { if(!batch.isEmpty())recordBatch(batch); }")
        s=block(s,'            metrics.counter("transit.history.failed")','        } finally { writer.unlock(); }',
                '            System.err.println("Observation write failed: "+e.getClass().getSimpleName());')
        s=s.replace("queue.close();","")
    if name=="RailService":
        s=block(s,"    private final Cache<Key,Lookup> recent=", "    private Lookup query(",
                """    private final Expiring<Key,Lookup> recent=new Expiring<>(24,v->v.table().links().isEmpty()?30000:300000);
    private final Expiring<Key,Boolean> failed=new Expiring<>(24,v->30000);""")
    if name=="TransitService":
        s=block(s,"    private final Amap amap;", "    RailService.Schedule trains(", template(name))
        s=s.replace("calendars==null?Coaches.calendar:calendars.snapshot()","Coaches.calendar")
        s=s.replace('if(mode.equals("forecast") || !amap.configured())','')
        s=block(s,"        boolean onlineRoutes=", "            var trains=trainsFor(start,end,policy,observed.", "        {")
        s=s.replace("        var roadJobs=new LinkedHashMap<Leg,Future<Road>>();","")
        s=block(s,"        int feedLimit=", "        if(keys.size()>feedLimit)", "        int feedLimit=5;")
        s=block(s,"        if(traffic && onlineRoutes) {", "        for(var key:jobs.keySet())")
        s=block(s,"        for(var l:roadJobs.keySet())", "        if(live.timedOut())")
        s=s.replace('            metrics.counter("transit.live.timeout").increment();','')
        s=s.replace("if (!traffic || !onlineRoutes) ","").replace("if (!onlineRoutes) notes.add(", "notes.add(")
        s=s.replace("null,now,!onlineRoutes,calendar","null,now,true,calendar")
        s=s.replace('onlineRoutes?"GCJ02":"WGS84"','"WGS84"')
        s=s[:s.index("    private List<Candidate> cityRoutes(")]+'}\n'
    if name=="LiveQuery":
        s=s.replace("CompletableFuture.failedFuture(new TimeoutException())","Compat.timeout()")

    s=re.sub(r'^import (org\.springframework|org\.slf4j|jakarta\.|io\.micrometer|com\.github\.benmanes).*?;\n','',s,flags=re.M)
    s=re.sub(r'@(Component|Service|Autowired|PreDestroy)\b\s*|@Value\("[^"]+"\)\s*','',s)
    s=re.sub(r'(getClass\(\)|\w+\.class)\.getResourceAsStream\(', 'PhoneData.open(',s)
    s=s.replace("java.util.Map.of(","Compat.map(").replace("Map.of(","Compat.map(")
    for old,new in (
        ("Math.clamp(","Compat.clamp("), ("List.of(","Compat.list("),
        ("List.copyOf(","Compat.copy("), ("Set.of(","Compat.set("), ("Map.copyOf(","Compat.copyMap("),
        ("Collectors.toUnmodifiableMap(","Collectors.toMap("),
        (".toList()",".collect(java.util.stream.Collectors.toList())"),
        ("matches.getFirst()","matches.iterator().next()"), (".getFirst()",".get(0)"),
        ("path.reversed()","Compat.reversed(path)"), ("rides.getLast()","Compat.last(rides)"),
        ("b.shape().getLast()","Compat.last(b.shape())"), ("a.shape().getLast()","Compat.last(a.shape())"),
        ("leg.shape().getLast()","Compat.last(leg.shape())"), ("path.getLast()","Compat.last(path)"),
        (".isBlank()",".trim().isEmpty()"), (".strip()",".trim()"),
        ("waits.isEmpty()","!waits.isPresent()"), ("intervals.isEmpty()","!intervals.isPresent()"),
        (".toSeconds()",".getSeconds()"), (".orElseThrow()",".get()")):
        s=s.replace(old,new)
    return s


def generate():
    GENERATED.mkdir(parents=True,exist_ok=True)
    for name in NAMES:
        s=(SHARED/(name+".java")).read_text(encoding="utf-8")
        (GENERATED/(name+".java")).write_text(adapt(name,s),encoding="utf-8")


if __name__=="__main__":
    generate()
