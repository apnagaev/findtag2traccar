package biz.nagaev.tagbridge;

import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import com.mytag.sdk.TagDeviceData;

/** All responses are synthetic. Only installed in this standalone test VM. */
final class CloudFixture {
    static boolean expire=false;
    static int sent;
    static int logins;
    static final String FAKE="00112233445566778899aabbccddeeff00112233445566778899aabb";
    static final long TIME=1787970600000L;
    static List<String> requests=new ArrayList<>();
    static String response(String path){
        if(path.equals("/fit/registerOrlogin")){
            logins++;
            return """
                {"code":0,"message":"OK","data":{"accountId":"123","username":"demo",
                "accessToken":"unit-test","accessTokenExpire":1999999999000}}""";
        }
        if(path.equals("/fit/share/deviceAndShareDeviceList")){
            return """
                {"code":0,"message":"OK","data":[{"id":"123","deviceName":"Keys","publicKey":"%s",
                "deviceType":"1","mac":"00:00:00:00:00:00","deviceId":"demo","batteryLevel":"83","type":"1"},
                {"id":"124","deviceName":"Bag","publicKey":"%s","deviceType":"1","type":"2"}]}"""
                .formatted(FAKE,"ff"+FAKE.substring(2));
        }
        if(path.equals("/fit/deviceData")){
            return """
                {"code":0,"message":"OK","data":[{"coordinate":"113.934528,22.540503",
                "collectionTime":"2026-08-29 10:30:00","status":"42","batteryLevel":"85"}]}""";
        }
        throw new AssertionError("Unexpected SDK call in test");
    }

    static void install() {
        URL.setURLStreamHandlerFactory(protocol->new URLStreamHandler(){
            protected URLConnection openConnection(URL u) throws IOException {
                if(!"https".equals(protocol) || !u.getHost().equals("server.findtag.top"))
                    throw new AssertionError("Unexpected destination");
                requests.add(u.getPath());
                return new HttpURLConnection(u){
                    public boolean usingProxy(){return false;}
                    public void connect(){}
                    public void disconnect(){}
                    public int getResponseCode(){return expire?401:200;}
                    public OutputStream getOutputStream(){return OutputStream.nullOutputStream();}
                    public InputStream getErrorStream(){return InputStream.nullInputStream();}
                    public InputStream getInputStream(){
                        return new ByteArrayInputStream(response(u.getPath()).getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
    }

    public static void main(String[] args) throws Exception {
        install();
        Path state=Files.createTempDirectory("fttest");
        Path cred=state.resolve("account");
        Files.writeString(cred,"demo\nfixture-only\n");
        Cloud cloud=new Cloud(cred);
        var list=cloud.devices();
        System.out.println("SDK fixtures: "+list.size()+" tags");
        if(list.size()!=2)throw new AssertionError("wrong count");
        var tag=list.values().iterator().next();
        List<TagDeviceData> fixes=cloud.fixes(tag,0);
        if(fixes.size()!=1)throw new AssertionError("wrong fix count");
        var p=fixes.getFirst();
        System.out.println(Transfer.payload("unit1",p));
        if(p.getLatitude()!=22.540503 || p.getLongitude()!=113.934528 || p.getCollectionTimeMs()!=TIME)
            throw new AssertionError("invalid time or coordinates");
        if(!cloud.fixes(tag,TIME).isEmpty())throw new AssertionError("duplicate");
        if(logins!=1)throw new AssertionError("session not reused");
        Service.Sender sink=(url,id,fix,query)->{
            if (!id.equals("DEMO123") || !fix.getDeviceKey().getDeviceKey().equals(FAKE))throw new AssertionError("incorrect mapping");
            sent++;
        };
        Service s=new Service(state,state.resolve("links.tsv"),cloud,"https://target.invalid","POST",300,sink);
        ByteArrayOutputStream inventory=new ByteArrayOutputStream();
        Service.discover(cloud,new PrintStream(inventory,true,StandardCharsets.UTF_8),Map.of());
        String output=inventory.toString(StandardCharsets.UTF_8);
        if(!output.contains(tag.ref()+":") || output.contains(FAKE) || output.contains("unit-test")
                || output.contains("fixture-only") || sent!=0)throw new AssertionError("discovery privacy");
        Files.writeString(state.resolve("links.tsv"),tag.ref()+"\tDEMO123\n");
        inventory.reset();
        Service.discover(cloud,new PrintStream(inventory,true,StandardCharsets.UTF_8),Service.links(state.resolve("links.tsv")));
        output=inventory.toString(StandardCharsets.UTF_8);
        if(!output.contains("Уже настроена · Keys") || !output.contains(tag.ref()+":DEMO123") || !output.contains("Новая · Bag"))throw new AssertionError("discovery mappings");
        if(sent!=0 || !s.cycle(true) || sent!=0)throw new AssertionError("configure/dry run must not publish");
        Service failed=new Service(state,state.resolve("links.tsv"),cloud,"https://target.invalid","POST",300,
                (a,b,c,d)->{throw new Transfer.Rejected(503);});
        if(failed.cycle(false))throw new AssertionError("Failed transfer acknowledged");
        if(Files.exists(state.resolve("last-ok")))throw new AssertionError("Failed attempt healthy");
        if(!s.cycle(false) || sent!=1 || !Files.exists(state.resolve("last-ok")))
            throw new AssertionError("restart delivery or health status");
        Service restarted=new Service(state,state.resolve("links.tsv"),cloud,"https://target.invalid","POST",300,sink);
        if(!restarted.cycle(false) || sent!=1)throw new AssertionError("duplicate after restart");
        if(logins!=1)throw new AssertionError("more than one login");
        if(Files.readString(state.resolve("links.tsv")).contains(FAKE))throw new AssertionError("raw key persisted");
        Files.writeString(state.resolve("links.tsv"),"1".repeat(64)+"\tid1\n"+"2".repeat(64)+"\n");
        try {s.cycle(false);throw new AssertionError("bad mapping");} catch(Service.Config expected){}
        expire=true;
        try {cloud.devices();throw new AssertionError("expired session accepted");}
        catch(Cloud.Error expected){System.out.println("session failure classification: "+expected.code);}
        System.out.println("OK: SDK session, list, latest, history, selection, dry run, 503 retry, health, restart, mapping validation");
        System.exit(0);
    }
}
