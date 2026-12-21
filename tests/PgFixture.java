package biz.nagaev.tagbridge;

import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.*;

/** Opt-in test, use only a disposable local PostgreSQL database. */
final class PgFixture {
    static void expect(boolean ok) { if(!ok)throw new AssertionError(); }
    static void waitFor(Path path,int seconds) throws InterruptedException {
        for(int i=0;i<seconds*20;i++){
            if(Files.isRegularFile(path))return;
            Thread.sleep(50);
        }
        throw new AssertionError("timeout: "+path);
    }
    public static void main(String[] args) throws Exception {
        Path config=Path.of(args[0]);
        String binding="test-"+UUID.randomUUID();
        try(PgState leader=new PgState(config); PgState next=new PgState(config); PgState other=new PgState(config)){
            leader.prepare();
            next.prepare();
            expect(leader.acquire("First"));
            expect(!next.acquire("first"));
            expect(other.acquire("second"));
            other.guard();
            try {next.guard(); throw new AssertionError("standby");} catch(PgState.Lost expected){}
            expect(leader.read(binding,95)==95);
            leader.save(binding,100);
            leader.save(binding,99);
            expect(leader.read(binding,80)==100);
            leader.close();
            try {leader.guard(); throw new AssertionError("closed session");} catch(PgState.Lost expected){}
            expect(next.acquire("first"));
            expect(next.read(binding,70)==100);
        }

        CloudFixture.install();
        Path first=Files.createTempDirectory("ft-a"), second=Files.createTempDirectory("ft-b");
        Files.writeString(first.resolve("account"),"demo\nfixture-only\n");
        Cloud cloud=new Cloud(first.resolve("account"));
        String ref=cloud.devices().keySet().iterator().next();
        String id="id"+UUID.randomUUID();
        String target="https://target.invalid/";
        Path mapping=Files.writeString(first.resolve("links.tsv"),ref+"\t"+id+"\n");
        String checkpoint="sent-"+Cloud.digest(ref+"\n"+id+"\n"+target);
        Files.writeString(first.resolve(checkpoint),Long.toString(CloudFixture.TIME-10000));
        int[] sent={0};
        Service.Sender sink=(url,device,point,method)->sent[0]++;
        Service a=new Service(first,mapping,cloud,target,"POST",60,sink);
        Service b=new Service(second,mapping,cloud,target,"POST",60,sink);
        try(PgState x=new PgState(config);PgState y=new PgState(config)){
            expect(x.acquire("demo"));
            expect(!y.acquire("demo"));
            expect(a.cycle(false,x));
            expect(sent[0]==1);
            x.close();
            expect(y.acquire("demo"));
            expect(b.cycle(false,y));
            expect(sent[0]==1);
            expect(Files.readString(second.resolve(checkpoint)).equals(Long.toString(CloudFixture.TIME)));
            y.close();
            try {b.cycle(false,y);throw new AssertionError("no DB");} catch(PgState.Lost expected){}
            expect(sent[0]==1);
        }
        // Exercise the real polling loop with independent state directories and real sessions.
        Files.delete(first.resolve("last-ok"));
        Files.delete(second.resolve("last-ok"));
        Files.delete(second.resolve(checkpoint));
        try(var workers=Executors.newFixedThreadPool(2)){
            var active=workers.submit(()->a.clustered(first.resolve("account"),"run",config));
            try {
                waitFor(first.resolve("last-ok"),5);
                var standby=workers.submit(()->b.clustered(first.resolve("account"),"run",config));
                try {
                    waitFor(second.resolve("last-ok"),5);
                    expect(!Files.exists(second.resolve(checkpoint)));
                    active.cancel(true);
                    waitFor(second.resolve(checkpoint),15);
                    waitFor(second.resolve("last-ok"),5);
                    expect(!standby.isDone() && sent[0]==1);
                } finally {standby.cancel(true);}
            } finally {active.cancel(true);}
        }
        System.out.println("OK: PostgreSQL leader, standby, second account, lock loss, migration, failover and replay");
        System.exit(0);
    }
}
