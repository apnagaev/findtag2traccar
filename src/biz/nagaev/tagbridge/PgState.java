package biz.nagaev.tagbridge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;

/** One direct session per worker. No pool or automatic reconnect on lock loss. */
final class PgState implements AutoCloseable {
    static final class Lost extends IOException {
        Lost() { super("PostgreSQL session unavailable"); }
        Lost(SQLException e) { super("PostgreSQL session unavailable",e); }
    }
    private final Connection db;
    private boolean leader;
    private long key;

    PgState(Path config) throws Exception {
        List<String> p=Files.readAllLines(config);
        if(p.size()!=6 || !p.get(0).matches("[a-zA-Z0-9.-]+") || !p.get(1).matches("[0-9]{1,5}")
                || !p.get(2).matches("[a-zA-Z0-9_-]+") || p.get(3).isBlank() || p.get(4).isEmpty()
                || !Set.of("disable","require","verify-full").contains(p.get(5)))
            throw new Service.Config("Проверь параметры FT_PG_*.");
        Properties props=new Properties();
        props.setProperty("user",p.get(3));
        props.setProperty("password",p.get(4));
        props.setProperty("sslmode",p.get(5));
        if(p.get(5).equals("verify-full"))
            props.setProperty("sslfactory","org.postgresql.ssl.DefaultJavaSSLFactory");
        props.setProperty("connectTimeout","6");
        props.setProperty("loginTimeout","10");
        props.setProperty("socketTimeout","10");
        props.setProperty("ApplicationName","findtag2traccar");
        props.setProperty("options","-c idle_session_timeout=180s -c statement_timeout=8s -c lock_timeout=5s");
        db=DriverManager.getConnection("jdbc:postgresql://"+p.get(0)+":"+p.get(1)+"/"+p.get(2),props);
    }

    /** Called before the Compose upgrade while the old process can still be running. */
    void prepare() throws SQLException {
        try(var sql=db.createStatement()){
            sql.executeUpdate("""
                CREATE TABLE IF NOT EXISTS public.findtag_sent (
                  binding text PRIMARY KEY, sent_ms bigint NOT NULL CHECK (sent_ms > 0)
                )
                """);
            sql.executeUpdate("UPDATE public.findtag_sent SET sent_ms=sent_ms WHERE false");
        }
    }

    boolean acquire(String username) throws SQLException {
        if(leader)throw new IllegalStateException("Already locked");
        key=Long.parseUnsignedLong(Cloud.digest("findtag2traccar\n"+username.strip().toLowerCase(Locale.ROOT))
                .substring(0,16),16);
        try(var q=db.prepareStatement("SELECT pg_try_advisory_lock(?)")){
            q.setLong(1,key);
            try(var r=q.executeQuery()){r.next();leader=r.getBoolean(1);return leader;}
        }
    }

    /** Verify ownership on the same connection, including immediately before each POST/GET. */
    void guard() throws Lost {
        if(!leader)throw new Lost();
        try(var q=db.prepareStatement("""
             SELECT 1 FROM pg_catalog.pg_locks
             WHERE pid=pg_backend_pid() AND locktype='advisory' AND granted
             AND mode='ExclusiveLock' AND objsubid=1 AND classid::bigint=? AND objid::bigint=?
             """)){
            q.setLong(1,key>>>32);
            q.setLong(2,key & 0xffffffffL);
            try(var r=q.executeQuery()){if(!r.next())throw new Lost();}
        }catch(SQLException e){throw new Lost(e);}
    }

    long read(String binding,long local) throws Lost {
        guard();
        try(var q=db.prepareStatement("SELECT sent_ms FROM public.findtag_sent WHERE binding=?")){
            q.setString(1,binding);
            long previous;
            try(var r=q.executeQuery()){previous=r.next()?r.getLong(1):0L;}
            if(local>previous)save(binding,local); // import v1.1 progress without moving backwards
            return Math.max(previous,local);
        }catch(SQLException e){throw new Lost(e);}
    }

    void save(String binding,long stamp) throws Lost {
        guard();
        try(var q=db.prepareStatement("""
              INSERT INTO public.findtag_sent AS t(binding, sent_ms) VALUES(?, ?)
              ON CONFLICT (binding) DO UPDATE SET sent_ms=greatest(t.sent_ms,excluded.sent_ms)
              """)){
            q.setString(1,binding);
            q.setLong(2,stamp);
            q.executeUpdate();
        }catch(SQLException e){throw new Lost(e);}
    }

    @Override public void close() throws SQLException {db.close();}
}
