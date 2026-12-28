package cn.njtransit;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static cn.njtransit.TravelPlan.*;

class ItineraryStoreTest {
    @TempDir Path dir;
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    private static final String A=ItineraryStore.workspace("a".repeat(32));
    private static final String B=ItineraryStore.workspace("b".repeat(32));
    private ItineraryStore open(){return new ItineraryStore(json,"","","",dir.resolve("trips.sqlite").toString(),false);}
    private TravelPlan plan(String label,String train) {
        return new TravelPlan(label,"扬州市图书馆",EXAMPLE_DAY.atTime(15,44),5000,null,
                train==null?null:new Ticket(EXAMPLE_DAY,train,"扬州站","南京站",LocalTime.of(16,45),EXAMPLE_DAY.atTime(17,35),false),
                List.of(new Visit("面试","总统府",EXAMPLE_DAY.atTime(18,15),15,30))).normalized();
    }

    @Test void publicTripsRemainCompatibleAndThePreferenceIsVersioned() throws Exception {
        var defaults=plan("示例","C3868");
        var old=json.<com.fasterxml.jackson.databind.node.ObjectNode>valueToTree(defaults);
        old.remove("taxi");
        assertEquals(defaults,json.treeToValue(old,TravelPlan.class));
        var p=new TravelPlan(defaults.title(),defaults.origin(),defaults.startAt(),defaults.maxWalk(),
                defaults.maxTransfers(),defaults.ticket(),defaults.visits(),"start").normalized();
        var store=open();
        var saved=store.save(A,null,null,defaults);
        var revised=store.save(A,saved.id(),saved.revision(),p);
        store.close();
        var again=open();
        try {
            assertEquals(revised,again.list(A).getFirst());
            var versions=again.history(A,saved.id());
            assertEquals("start",versions.getFirst().plan().taxi());
            assertEquals("off",versions.getLast().plan().taxi());
        } finally {again.close();}
    }

    @Test void revisionsSurviveRestartAndDeletionErasesHistory() {
        var first=open();
        var a=first.save(A,null,null,plan("一","C3868"));
        assertEquals(1,a.revision());
        assertEquals(a.id(),first.save(A,null,null,plan("一","C3868")).id());
        assertTrue(first.list(B).isEmpty());
        assertThrows(ItineraryStore.Missing.class,()->first.history(B,a.id()));
        assertThrows(ItineraryStore.Stale.class,()->first.delete(B,a.id(),1));
        first.close();
        var again=open();
        try {
            assertEquals(a,again.list(A).getFirst());
            var b=again.save(A,a.id(),1L,plan("二","C3868"));
            assertEquals(2,b.revision());
            assertEquals(2,again.save(A,a.id(),1L,plan("二","C3868")).revision());
            assertThrows(ItineraryStore.Stale.class,()->again.save(A,a.id(),1L,plan("过期","C3868")));
            assertEquals(List.of(b,a),again.history(A,a.id()));
            assertThrows(ItineraryStore.Stale.class,()->again.delete(A,b.id(),1L));
            again.delete(A,a.id(),2);
            assertTrue(again.list(A).isEmpty());
            assertThrows(ItineraryStore.Missing.class,()->again.history(A,a.id()));
        } finally { again.close(); }
    }

    @Test void concurrentUpdatesHaveOneWinnerAndRetryIsSafe() throws Exception {
        var store=open();
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var pool=new ArrayList<Future<Saved>>();
            for(int i=0;i<12;i++)pool.add(executor.submit(()->store.save(A,null,null,plan("同时导入","C3868"))));
            var ids=new HashSet<String>();
            for(var future:pool)ids.add(future.get().id());
            assertEquals(1,ids.size());assertEquals(1,store.list(A).size());
            String id=ids.iterator().next();
            List<Future<Boolean>> attempts=new ArrayList<>();
            for(int i=0;i<8;i++){
                String name="变更"+i;
                attempts.add(executor.submit(()->{
                    try{store.save(A,id,1L,plan(name,"C3868"));return true;}
                    catch(ItineraryStore.Stale expected){return false;}
                }));
            }
            int winners=0;
            for(var x:attempts)if(x.get())winners++;
            assertEquals(1,winners);assertEquals(2,store.history(A,id).size());
        } finally{store.close();}
    }

    @Test void uniqueTicketAndHistoryAreTransactional(){
        var store=open();
        try{checkConflict(store,A,B);} finally{store.close();}
    }
    private void checkConflict(ItineraryStore store,String space,String other) {
        var one=store.save(space,null,null,plan("第一次","C3868"));
        var two=store.save(space,null,null,plan("第二次","C426"));
        var independent=store.save(other,null,null,plan("另一个工作区","C3868"));
        assertThrows(ItineraryStore.Stale.class,()->store.save(space,two.id(),1L,plan("相同车票","C3868")));
        assertEquals(List.of(two),store.history(space,two.id()));
        assertEquals(two,store.save(space,null,null,plan("第二次","C426")));
        assertEquals(2,store.save(space,two.id(),1L,plan("新标题","C426")).revision());
        assertEquals(2,store.history(space,two.id()).size());
        store.delete(space,one.id(),1); store.delete(space,two.id(),2); store.delete(other,independent.id(),1);
        assertTrue(store.list(space).isEmpty());
    }

    @Test @EnabledIfEnvironmentVariable(named="TRANSIT_TEST_URL",matches="jdbc:mysql://.+/transit_test(\\?.*)?")
    void mysqlUsesTheSameTransactionContract(){
        var db=new ItineraryStore(json,System.getenv("TRANSIT_TEST_URL"),System.getenv("TRANSIT_TEST_USER"),
                System.getenv("TRANSIT_TEST_PASSWORD"),"",false);
        try{checkConflict(db,ItineraryStore.digest(UUID.randomUUID().toString()),ItineraryStore.digest(UUID.randomUUID().toString()));}
        finally{db.close();}
    }
}
