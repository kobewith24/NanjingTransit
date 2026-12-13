package cn.njtransit;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="TRANSIT_TEST_URL",matches="jdbc:mysql://.+/transit_test(\\?.*)?")
class MySqlStoreTest {
    private MySqlStore open() {
        return new MySqlStore(System.getenv("TRANSIT_TEST_URL"),System.getenv("TRANSIT_TEST_USER"),
                System.getenv("TRANSIT_TEST_PASSWORD"));
    }

    @Test void migrationDedupTransactionAndRestart(@TempDir Path dir) throws Exception {
        var local=new JsonlStore(new ObjectMapper().findAndRegisterModules(),dir.resolve("samples").toString());
        var t=Instant.parse("2026-12-01T00:10:23.123456789Z");
        String line="南京·65路"+UUID.randomUUID();
        var row=new History.Sample(t,"wait",line,"明故宫","","宁工新寓",123);
        var second=new History.Sample(t.plusSeconds(600),"wait",line,"明故宫","","宁工新寓",456);
        var invalid=new History.Sample(t,"ride",line,"明故宫","总统府","宁工新寓",-1);
        local.append(List.of(row));
        try(var db=open()) {
            db.importFrom(local);
            db.importFrom(local);
            var dupe=new History.Sample(t.plusSeconds(1),"wait",line,"明故宫","","宁工新寓",666);
            assertEquals(List.of(row),db.append(List.of(dupe)));
            assertThrows(org.apache.ibatis.exceptions.PersistenceException.class,()->db.append(List.of(second,invalid)));
        }
        try(var db=open()) {
            var restored=new ArrayList<History.Sample>();
            db.restore(t,r->{if(r.line().equals(line))restored.add(r);});
            assertEquals(List.of(row),restored);
            assertEquals(List.of(second),db.append(List.of(second)));
            restored.clear();
            db.restore(t.plusNanos(1),r->{if(r.line().equals(line))restored.add(r);});
            assertEquals(List.of(second),restored);
        }
    }
}
