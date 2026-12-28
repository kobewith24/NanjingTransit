    private final RailService railway;
    private final Feeds feeds;
    private final Clock clock;
    private final int budgetMillis=4600;
    private final boolean demo;
    private final ExecutorService io=Executors.newFixedThreadPool(5);
    private final Semaphore lane=new Semaphore(1);

    TransitService(LocalNetwork network,History history,Clock clock,boolean demo,
                   RailService railway,Feeds feeds) throws java.io.IOException {
        this.railway=railway;
        this.local=network;
        this.history=history;
        this.forecast=new Forecast(history);
        this.clock=clock;
        this.demo=demo;
        this.feeds=feeds;
    }

    void close() { io.shutdownNow(); }

    private List<Candidate> search(String start,String end,int maxWalk,Instant when,Forecast model,
                                   Set<String> notes,String preference,CoachCalendar calendar,RailTimetable rail,
                                   boolean railOnly,Taxi.Request taxi) {
        if(!lane.tryAcquire())throw new IllegalArgumentException("上一条路线仍在计算中，请稍后重试");
        try {
            return local.routes(start,end,maxWalk,when,model,notes,preference,calendar,rail,railOnly,taxi);
        } finally { lane.release(); }
    }
