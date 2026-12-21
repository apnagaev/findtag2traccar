package biz.nagaev.tagbridge;

import com.mytag.sdk.TagDeviceData;
import java.io.*;
import java.net.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import javax.net.ssl.SSLException;
import static java.nio.file.StandardCopyOption.*;

public final class Service {
    private static final SecureRandom RANDOM=new SecureRandom();
    private final Path state, mapping;
    private final String url;
    private final boolean get;
    private final int interval;
    private final Cloud cloud;
    private final Sender transport;
    private final Path health;
    interface Sender {void send(String url,String id,TagDeviceData point,boolean query) throws IOException;}
    static final class Config extends Exception { Config(String msg){super(msg);} }

    Service(Path dir,Path mapping,Cloud api,String target,String mode,int seconds,Sender transport) throws Config {
        state=dir;this.mapping=mapping;cloud=api;interval=seconds;
        try {url=Transfer.endpoint(target);}
        catch(IllegalArgumentException e){throw new Config("Проверьте адрес TRACCAR_URL. Нужен HTTPS без логина и query-параметров.");}
        if(!Set.of("GET","POST").contains(mode))throw new Config("TRACCAR_METHOD должен быть GET или POST.");
        if(seconds<60 || seconds>18000)throw new Config("INTERVAL_SECONDS должен быть в диапазоне 60–18000.");
        get="GET".equals(mode);
        this.transport=transport;
        health=state.resolve("last-ok");
    }

    private static void writeFile(Path file,String text) throws IOException {
        Path tmp=Files.createTempFile(file.getParent(),".new-",".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            Files.writeString(tmp,text,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING,StandardOpenOption.SYNC);
            Files.move(tmp,file,REPLACE_EXISTING,ATOMIC_MOVE);
        } finally {Files.deleteIfExists(tmp);}
    }

    static Map<String,String> links(Path path) throws Exception {
        Map<String,String> links=new LinkedHashMap<>();
        Set<String> used=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if(!Files.exists(path))return links;
        for(String line:Files.readAllLines(path)){
            if(line.isBlank() || line.startsWith("#"))continue;
            String[] parts=line.split("\t",-1);
            if(parts.length!=2 || !parts[0].matches("[0-9a-f]{64}") || !Transfer.validId(parts[1])
                    || !used.add(parts[1]) || links.putIfAbsent(parts[0],parts[1])!=null)
                throw new Config("Некорректная или повторяющаяся привязка в links.tsv.");
        }
        return links;
    }

    private static String proposed() {
        String alphabet="23456789abcdefghjkmnpqrstuvwxyz";
        StringBuilder id=new StringBuilder();
        for(int i=0;i<10;i++)id.append(alphabet.charAt(RANDOM.nextInt(alphabet.length())));
        return id.toString();
    }

    static void discover(Cloud cloud, PrintStream out, Map<String,String> linked) throws Exception {
        var devices=cloud.devices();
        if(devices.isEmpty())throw new Config("Нет доступных меток в этом аккаунте FindTag.");
        out.println("Доступно меток — "+devices.size()+". Отправка в Traccar отключена.");
        Set<String> used=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        used.addAll(linked.values());
        for(Cloud.Tag tag:devices.values()){
            if(linked.containsKey(tag.ref())){
                out.println("Уже настроена · "+tag.label()+"  "+tag.ref()+":"+linked.get(tag.ref()));
                continue;
            }
            String suggestion;
            do { suggestion=proposed(); } while(!used.add(suggestion));
            out.println("Новая · "+tag.label()+"  "+tag.ref()+":"+suggestion);
        }
    }

    private static long stamp(Path path) throws IOException {
        if(!Files.exists(path))return 0;
        try {
            long v=Long.parseLong(Files.readString(path).strip());
            if(v<946684800000L || v>System.currentTimeMillis()+300000L)throw new NumberFormatException();
            return v;
        }catch(NumberFormatException e){throw new IOException("invalid state");}
    }

    boolean cycle(boolean dryRun) throws Exception {
        return cycle(dryRun,null);
    }

    boolean cycle(boolean dryRun,PgState pg) throws Exception {
        Map<String,String> selected=links(mapping);
        if(selected.isEmpty())throw new Config("Заполни FINDTAG_LINKS в .env и повтори запуск Ansible.");
        if(pg!=null)pg.guard();
        var available=cloud.devices();
        int n=0,errors=0;
        int[] sent={0};
        for(var row:selected.entrySet()){
            n++;
            Cloud.Tag tag=available.get(row.getKey());
            if(tag==null){errors++;log("Метка №"+n+" недоступна в FindTag. Проверь привязку.");continue;}
            try {
                String id=row.getValue();
                Path checkpoint=state.resolve("sent-"+Cloud.digest(tag.ref()+"\n"+id+"\n"+url));
                long local=stamp(checkpoint);
                String binding=checkpoint.getFileName().toString();
                long after=pg==null?local:pg.read(binding,local);
                if(pg!=null && after>local)writeFile(checkpoint,Long.toString(after));
                List<TagDeviceData> fixes=cloud.fixes(tag,after);
                if(dryRun){
                    System.out.println(tag.label()+" → "+id+" | Новых точек "+fixes.size()+
                            (fixes.isEmpty()?"":" | Последняя "+Instant.ofEpochMilli(fixes.getLast().getCollectionTimeMs())));
                    continue;
                }
                int count=Transfer.deliver(fixes,point->{
                    if(pg!=null)pg.guard();
                    transport.send(url,id,point,get);
                },time->{
                    if(pg!=null)pg.save(binding,time);
                    writeFile(checkpoint,Long.toString(time));
                    sent[0]++;
                });
                if(count>0)log("Метка №"+n+" · передано "+count+" · время позиции "+Instant.ofEpochMilli(fixes.getLast().getCollectionTimeMs()));
                if(after==0 && fixes.isEmpty())log("Метка №"+n+" · в FindTag пока нет пригодных координат.");
            }catch(PgState.Lost e){throw e;}
            catch(Cloud.Error e){
                if("authenticationFailed".equals(e.code) || "loginCooldown".equals(e.code))throw e;
                errors++;log("Метка №"+n+" · "+explain(e));
            }catch(IOException e){errors++;log("Метка №"+n+" · "+explain(e));}
        }
        log((dryRun?"Проверка без отправки":"Синхронизация")+" · меток "+selected.size()+" · передано "+sent[0]+" · ошибок "+errors);
        if(!dryRun && errors==0)writeFile(health,Long.toString(System.currentTimeMillis()));
        return errors==0;
    }

    static String explain(Exception e) {
        if(e instanceof Config)return e.getMessage();
        if(e instanceof PgState.Lost && e.getCause() instanceof java.sql.SQLException sql)return explain(sql);
        if(e instanceof java.sql.SQLException sql)return "PostgreSQL · SQLSTATE "+sql.getSQLState()+" · проверь соединение, TLS и права.";
        if(e instanceof PgState.Lost)return "PostgreSQL · нет блокировки отправителя.";
        if(e instanceof Cloud.Error x)return switch(x.code){
            case "authenticationFailed" -> "FindTag · требуется повторный вход. Проверь логин и пароль.";
            case "loginCooldown" -> "FindTag · пауза перед повторной авторизацией.";
            case "networkError","sdkTimeout" -> "FindTag · ошибка сети или тайм-аут.";
            default -> "FindTag · "+x.code;
        };
        if(e instanceof Transfer.Rejected r){
            if(r.code==400||r.code==404)return "Traccar HTTP "+r.code+" · проверь ID и адрес OsmAnd.";
            if(r.code>=200&&r.code<400)return "Traccar · HTML или перенаправление вместо ответа OsmAnd.";
            return "Traccar · HTTP "+r.code;
        }
        if(e instanceof SSLException)return "Ошибка TLS. Проверь сертификат сервера и время.";
        if(e instanceof AccessDeniedException || e instanceof NoSuchFileException)return "Нет файла или нет доступа. Проверь config/account и каталог state.";
        if(e instanceof FileSystemException)return "Ошибка записи состояния. Проверь диск и права на state.";
        if(e instanceof SocketTimeoutException || e instanceof ConnectException || e instanceof UnknownHostException)
            return "Сервер недоступен. Проверь DNS и сеть.";
        return "Ошибка · "+e.getClass().getSimpleName();
    }

    static void log(String s){System.out.println(Instant.now()+"  "+s);}
    static final Path PG=Path.of("/run/findtag/postgres");

    int clustered(Path account,String cmd,Path dbConfig) throws Exception {
        boolean run=cmd.equals("run");
        String login=Files.readAllLines(account).getFirst();
        if(run)Files.deleteIfExists(health);
        while(true){
            try(var pg=new PgState(dbConfig)){
                boolean reported=false;
                while(!pg.acquire(login)){
                    if(!run)throw new Config("Аккаунт уже обрабатывается другим узлом.");
                    if(!reported){log("Роль STANDBY · отправка отключена");reported=true;}
                    writeFile(health,Long.toString(System.currentTimeMillis()));
                    Thread.sleep(10000L);
                }
                if(!run)return cycle(cmd.equals("check"),pg)?0:1;
                Files.deleteIfExists(health);
                log("Роль ACTIVE · блокировка PostgreSQL получена");
                while(true){
                    boolean ok;
                    try{ok=cycle(false,pg);}
                    catch(PgState.Lost e){throw e;}
                    catch(Exception e){log(explain(e));ok=false;}
                    if(!ok){
                        log("Цикл не завершён · освобождаю блокировку для резерва");
                        break;
                    }
                    for(int left=interval;left>0;left-=10){
                        Thread.sleep(Math.min(10,left)*1000L);
                        pg.guard();
                    }
                }
            }catch(java.sql.SQLException | PgState.Lost e){
                if(!run)throw e;
                log(explain(e)+" Передача приостановлена.");
                Files.deleteIfExists(health);
                Thread.sleep(10000L);
                continue;
            }
            Files.deleteIfExists(health);
            Thread.sleep(Math.min(interval,60)*1000L);
        }
    }

    static int run(String cmd) throws Exception {
        Path dir=Path.of("/state");
        int interval=Integer.parseInt(System.getenv().getOrDefault("INTERVAL_SECONDS","300"));
        if("health".equals(cmd)){
            Path ok=dir.resolve("last-ok");
            if(!Files.isRegularFile(ok))return 1;
            long age=System.currentTimeMillis()-stamp(ok);
            return age>=0 && age<=(2L*interval+120)*1000?0:1;
        }
        if("db-check".equals(cmd)){
            try(var pg=new PgState(PG)){pg.prepare();}
            log("PostgreSQL · таблица готова");
            return 0;
        }
        if(!Set.of("run","discover","check","once").contains(cmd))
            throw new Config("Доступны discover, check, once, run, health.");
        Path account=Path.of("/run/findtag/account");
        if(cmd.equals("discover")){
            discover(new Cloud(account),System.out,links(Path.of("/run/findtag/links.tsv")));
            return 0;
        }
        try(var channel=FileChannel.open(dir.resolve("worker.lock"),StandardOpenOption.WRITE,StandardOpenOption.CREATE);
            var lock=channel.tryLock()){
            if(lock==null)throw new Config("Процесс уже работает. Сначала останови его через docker compose stop findtag.");
            var service=new Service(dir,Path.of("/run/findtag/links.tsv"),new Cloud(account),
                System.getenv().getOrDefault("TRACCAR_URL",""),
                System.getenv().getOrDefault("TRACCAR_METHOD","POST"),interval,Transfer::send);
            String mode=System.getenv().getOrDefault("FT_HA","local");
            if(cmd.equals("run"))log("FindTag → Traccar 1.2 · интервал "+interval+" с · "+(service.get?"GET":"POST")+" · "+mode);
            if(mode.equals("postgres"))return service.clustered(account,cmd,PG);
            if(!mode.equals("local") || Files.exists(PG))throw new Config("Проверь FT_HA. Отправка отключена.");
            if(!cmd.equals("run"))return service.cycle(cmd.equals("check"))?0:1;
            Files.deleteIfExists(service.health);
            while(true){
                try {service.cycle(false);}
                catch(Exception e){log(explain(e));}
                Thread.sleep(interval*1000L);
            }
        }
    }

    public static void main(String[] args) {
        int result;
        try{result=run(args.length==0?"run":args[0]);}
        catch(Exception e){log(explain(e));result=1;}
        catch(LinkageError e){log("Ошибка совместимости JVM и SDK · "+e.getClass().getSimpleName());result=2;}
        System.exit(result);
    }
}
