package cn.njtransit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import static cn.njtransit.TravelPlan.Saved;

/**
 * The server stores only the confirmed itinerary, not source text, screenshots,
 * model responses or map geometry. All lookups include a browser workspace.
 * Mutable head + append-only revisions are updated in a single transaction.
 */
@Repository
final class ItineraryStore {
    static final class Stale extends RuntimeException {
        Stale(String message) { super(message); }
    }
    static final class Missing extends RuntimeException {}
    static final class Unavailable extends RuntimeException {
        Unavailable(Throwable cause) { super("行程库暂不可用，请检查本机存储配置。",cause); }
    }
    private final ObjectMapper json;
    private final String url, user, password, sqlitePath;
    private final boolean demo;
    private volatile HikariDataSource connections;

    ItineraryStore(ObjectMapper json, @Value("${transit.mysql-url:}") String url,
                   @Value("${transit.mysql-user:}") String user, @Value("${transit.mysql-password:}") String password,
                   @Value("${transit.itinerary-file:data/itineraries.sqlite}") String file,
                   @Value("${transit.demo:false}") boolean demo) {
        this.json=json;
        this.demo=demo;
        this.url=demo?"":url; this.user=user; this.password=password;
        this.sqlitePath=demo?":memory:":file;
    }

    String engine() { return demo?"temporary":url.isBlank()?"sqlite":"mysql"; }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch(NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    static String workspace(String token) {
        if(token==null || !token.matches("[0-9a-f]{32,64}"))
            throw new IllegalArgumentException("行程工作区已失效，请刷新页面");
        return digest(token);
    }

    private synchronized HikariDataSource open() {
        if(connections!=null)return connections;
        HikariConfig cfg=new HikariConfig();
        cfg.setPoolName("itinerary-"+engine());
        cfg.setConnectionTimeout(5000);
        if(url.isBlank()) {
            if(!sqlitePath.equals(":memory:")) {
                try { Files.createDirectories(Path.of(sqlitePath).toAbsolutePath().getParent()); }
                catch(java.io.IOException failure) { throw new Unavailable(failure); }
            }
            cfg.setJdbcUrl("jdbc:sqlite:"+sqlitePath);
            cfg.setMaximumPoolSize(1);
            cfg.setMaxLifetime(0);
            cfg.setConnectionInitSql("PRAGMA busy_timeout=5000");
        } else {
            cfg.setJdbcUrl(url);cfg.setUsername(user);cfg.setPassword(password);
            cfg.setMaximumPoolSize(3);
        }
        HikariDataSource pool=null;
        try {
            pool=new HikariDataSource(cfg);
            try(var db=pool.getConnection();var sql=db.createStatement()) {
                sql.execute("""
                    CREATE TABLE IF NOT EXISTS trip_head (
                       workspace_id CHAR(64) NOT NULL, trip_id CHAR(36) NOT NULL, revision BIGINT NOT NULL,
                       payload TEXT NOT NULL, digest CHAR(64) NOT NULL, booking CHAR(64), updated_at BIGINT NOT NULL,
                       PRIMARY KEY(workspace_id,trip_id), UNIQUE (workspace_id,digest), UNIQUE(workspace_id,booking))
                    """);
                sql.execute("""
                    CREATE TABLE IF NOT EXISTS trip_history (
                       workspace_id CHAR(64) NOT NULL, trip_id CHAR(36) NOT NULL, revision BIGINT NOT NULL,
                       payload TEXT NOT NULL, updated_at BIGINT NOT NULL,
                       PRIMARY KEY(workspace_id,trip_id,revision))
                    """);
            }
            connections=pool;
            return pool;
        } catch(Exception failure) {
            if(pool!=null)pool.close();
            throw new Unavailable(failure);
        }
    }

    @PreDestroy public synchronized void close() {
        if(connections!=null)connections.close();
        connections=null;
    }

    private Connection connect() throws SQLException {
        var pool=connections;
        return (pool==null?open():pool).getConnection();
    }

    private Saved row(ResultSet rs) throws SQLException {
        try {
            return new Saved(rs.getString("trip_id"),rs.getLong("revision"),
                    json.readValue(rs.getString("payload"),TravelPlan.class),
                    Instant.ofEpochMilli(rs.getLong("updated_at")));
        } catch(java.io.IOException invalid) { throw new Unavailable(invalid); }
    }

    private static PreparedStatement statement(Connection db,String sql,Object...params) throws SQLException {
        var query=db.prepareStatement(sql);
        try {
            for(int i=0;i<params.length;i++) query.setObject(i+1,params[i]);
            return query;
        } catch(SQLException e) { query.close(); throw e; }
    }

    private List<Saved> many(String sql,Object...params) {
        try(var db=connect();var query=statement(db,sql,params);var rs=query.executeQuery()) {
            List<Saved> items=new ArrayList<>();
            while(rs.next())items.add(row(rs));
            return List.copyOf(items);
        }catch(SQLException e) {throw new Unavailable(e);}
    }

    List<Saved> list(String space) {
        return many("SELECT * FROM trip_head WHERE workspace_id=? ORDER BY updated_at DESC,trip_id",space);
    }

    List<Saved> history(String space,String id) {
        var results=many("SELECT * FROM trip_history WHERE workspace_id=? AND trip_id=? ORDER BY revision DESC",space,id);
        if(results.isEmpty())throw new Missing();
        return results;
    }

    private Saved lookup(Connection db,String space,String id,String hash) throws SQLException {
        String where=id==null?"digest=?":"trip_id=?";
        try(var query=statement(db,"SELECT * FROM trip_head WHERE workspace_id=? AND "+where,
                                space,id==null?hash:id);var rs=query.executeQuery()) {
            return rs.next()?row(rs):null;
        }
    }

    private static Stale stale() {
        return new Stale("另一页面已修改行程，请重新载入后再确认。");
    }

    // Keep external model, timetable and routing calls outside this short transaction.
    synchronized Saved save(String space,String id,Long previous,TravelPlan plan) {
        String payload;
        try {
            // Retain the serialized form (and idempotency key) of old public-only trips.
            if ("off".equals(plan.taxi())) {
                com.fasterxml.jackson.databind.node.ObjectNode fields=json.valueToTree(plan);
                fields.remove("taxi");
                payload=json.writeValueAsString(fields);
            } else payload=json.writeValueAsString(plan);
        }
        catch(java.io.IOException e){throw new Unavailable(e);}
        String hash=digest(payload);
        String ticket=plan.ticket()==null?null:digest(plan.ticket().identity());
        String key=id==null?UUID.randomUUID().toString():id;
        try(var db=connect()) {
            db.setAutoCommit(false);
            try {
                Saved now=lookup(db,space,id,hash);
                if(now!=null && now.plan().equals(plan)) {
                    db.commit(); return now; // request retry or identical import
                }
                if(id!=null && now==null)throw new Missing();
                if(id!=null && !Objects.equals(previous,now.revision()))throw stale();
                if(id==null && previous!=null && previous!=0)throw stale();
                long next=now==null?1:now.revision()+1;
                long time=System.currentTimeMillis();
                if(now==null) {
                    try(var insert=statement(db,"INSERT INTO trip_head (workspace_id,trip_id,revision,payload,digest,booking,updated_at) VALUES(?,?,?,?,?,?,?)",
                            space,key,next,payload,hash,ticket,time)) {insert.executeUpdate();}
                } else {
                    try(var update=statement(db,"UPDATE trip_head SET revision=?,payload=?,digest=?,booking=?,updated_at=? WHERE workspace_id=? AND trip_id=? AND revision=?",
                            next,payload,hash,ticket,time,space,key,previous)) {
                        if(update.executeUpdate()!=1) throw stale();
                    }
                }
                try(var append=statement(db,"INSERT INTO trip_history(workspace_id,trip_id,revision,payload,updated_at) VALUES(?,?,?,?,?)",
                        space,key,next,payload,time)) {append.executeUpdate();}
                db.commit();
                return new Saved(key,next,plan,Instant.ofEpochMilli(time));
            } catch(SQLException e) {
                db.rollback();
                if(e.getErrorCode()==19 || e.getErrorCode()==1062) {
                    Saved duplicate=lookup(db,space,id,hash);
                    if(duplicate!=null && duplicate.plan().equals(plan))return duplicate;
                    throw new Stale("该车票或行程已经保存。请从“我的行程”打开原记录，再导入变更。");
                }
                throw e;
            } catch(RuntimeException e) {db.rollback();throw e;}
        } catch(SQLException e) {throw new Unavailable(e);}
    }

    synchronized void delete(String space,String id,long revision) {
        try(var db=connect()) {
            db.setAutoCommit(false);
            try {
                try(var q=statement(db,"DELETE FROM trip_head WHERE workspace_id=? AND trip_id=? AND revision=?",space,id,revision)) {
                    if(q.executeUpdate()!=1)throw stale();
                }
                try(var q=statement(db,"DELETE FROM trip_history WHERE workspace_id=? AND trip_id=?",space,id)) {
                    q.executeUpdate();
                }
                db.commit();
            } catch(RuntimeException|SQLException e){db.rollback(); throw e;}
        } catch(SQLException e){throw new Unavailable(e);}
    }
}
