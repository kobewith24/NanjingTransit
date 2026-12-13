package cn.njtransit;

import com.zaxxer.hikari.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import org.apache.ibatis.annotations.*;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import static cn.njtransit.History.Sample;

/** The database is optional. Keep all connection and transaction ownership here.
 * Timestamps are stored losslessly, independent of the MySQL server's time zone. */
final class MySqlStore implements ObservationStore {
    private final HikariDataSource pool;
    private final SqlSessionFactory factory;

    record Row(String kind,String line,String fromStop,String toStop,String direction,
               long epoch,int nanos,int seconds) {
        Row(Sample s) {
            this(s.kind(),s.line(),s.from(),s.kind().equals("ride")?s.to():"",s.direction(),
                    s.at().getEpochSecond(),s.at().getNano(),s.seconds());
        }
        Sample sample() { return new Sample(Instant.ofEpochSecond(epoch,nanos),kind,line,fromStop,toStop,direction,seconds); }
    }

    interface Mapper {
        String COLUMNS="kind,line_name,from_stop,to_stop,direction,epoch_second,nanos,seconds";
        @Insert("""
            <script>
            INSERT INTO transit_observation (kind,line_name,from_stop,to_stop,direction,epoch_second,nanos,seconds)
            VALUES
            <foreach collection="rows" item="r" separator=",">
              (#{r.kind},#{r.line},#{r.fromStop},#{r.toStop},#{r.direction},#{r.epoch},#{r.nanos},#{r.seconds})
            </foreach>
            ON DUPLICATE KEY UPDATE id=id
            </script>
            """)
        void insert(@Param("rows") List<Row> rows);

        // Read the winner even if a second process published the same bucket first.
        @Select("<script>SELECT "+COLUMNS+" FROM transit_observation WHERE "+
                "(kind,line_name,from_stop,to_stop,direction,bucket) IN "+
                "<foreach collection='rows' item='r' open='(' close=')' separator=','>"+
                "(#{r.kind},#{r.line},#{r.fromStop},#{r.toStop},#{r.direction},FLOOR(#{r.epoch}/600))</foreach></script>")
        List<Row> stored(@Param("rows") List<Row> rows);

        @Select("SELECT "+COLUMNS+" FROM transit_observation WHERE epoch_second >= #{since}")
        @ResultType(Row.class)
        @Options(fetchSize=500)
        void restore(@Param("since") long since, ResultHandler<Row> handler);
    }

    MySqlStore(String url,String user,String password) {
        var conf=new HikariConfig();
        conf.setJdbcUrl(url);
        conf.setUsername(user);
        conf.setPassword(password);
        conf.setMaximumPoolSize(2);
        conf.setMinimumIdle(0);
        conf.setConnectionTimeout(3000);
        conf.addDataSourceProperty("connectTimeout","3000");
        conf.addDataSourceProperty("socketTimeout","10000");
        conf.addDataSourceProperty("useCursorFetch","true");
        pool=new HikariDataSource(conf);
        try (var db=pool.getConnection();var statement=db.createStatement();
             var sql=Objects.requireNonNull(getClass().getResourceAsStream("/db/observation.sql"))) {
            statement.execute(new String(sql.readAllBytes(),StandardCharsets.UTF_8));
            var config=new Configuration(new Environment("transit",new JdbcTransactionFactory(),pool));
            config.setLocalCacheScope(LocalCacheScope.STATEMENT);
            config.addMapper(Mapper.class);
            factory=new SqlSessionFactoryBuilder().build(config);
        } catch(Exception e) {
            pool.close();
            throw new IllegalStateException("无法初始化交通观测表，请检查数据库配置和权限",e);
        }
    }

    @Override public void restore(Instant oldest, Consumer<Sample> accept) {
        try (var session=factory.openSession()) {
            session.getMapper(Mapper.class).restore(oldest.getEpochSecond(),ctx->{
                var value=ctx.getResultObject().sample();
                if(!value.at().isBefore(oldest)) accept.accept(value);
            });
        }
    }

    @Override public List<Sample> append(List<Sample> batch) {
        if(batch.isEmpty())return List.of();
        try(var session=factory.openSession(false)) {
            var mapper=session.getMapper(Mapper.class);
            var rows=batch.stream().map(Row::new).toList();
            mapper.insert(rows);
            var stored=mapper.stored(rows).stream().map(Row::sample).toList();
            session.commit();
            return stored;
        }
    }

    void importFrom(JsonlStore source) throws IOException {
        var batch=new ArrayList<Sample>(250);
        source.restore(Instant.MIN,s->{
            batch.add(s);
            if(batch.size()==250) { append(batch); batch.clear(); }
        });
        append(batch);
    }

    @Override public void close() { pool.close(); }
}
