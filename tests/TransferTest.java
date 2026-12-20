package biz.nagaev.tagbridge;

import com.mytag.sdk.TagDeviceData;
import com.mytag.sdk.TagDeviceKey;
import com.mytag.sdk.TagDeviceDataQuery;
import com.mytag.sdk.TagDeviceDataPreset;
import com.sun.net.httpserver.*;
import javax.net.ssl.*;
import java.util.*;
import java.nio.file.*;
import java.security.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

public class TransferTest {
    static int checks=0;
    static final TagDeviceKey tag=new TagDeviceKey("fake-key-1");
    static final long t=1754500000123L;
    static TagDeviceData point(long ts,double lat,double lon,Integer battery,Integer accuracy){
        return new TagDeviceData(tag,ts,lon,lat,battery,accuracy,false);
    }
    static void expect(boolean ok) {
        if(!ok) throw new AssertionError("case "+(checks+1));
        checks++;
    }
    static void invalid(String url) {
        try {Transfer.endpoint(url);throw new AssertionError(url);} catch(IllegalArgumentException expected){ checks++; }
    }
    public static void main(String[] args) throws Exception {
        expect(Transfer.endpoint(" https://test.invalid ").equals("https://test.invalid/"));
        expect(Transfer.endpoint("https://test.invalid:8443/osmand").endsWith(":8443/osmand"));
        invalid("http://test.invalid");invalid("https://a:b@test.invalid");
        invalid("https://test.invalid/?id=x");invalid("https://test.invalid/#data");invalid("https://");
        invalid("https://test.invalid:70000");invalid("https://test.invalid\\@attacker.invalid");
        expect(!Transfer.validId("a&lat=0"));expect(Transfer.validId("00123"));expect(!Transfer.validId(""));
        TagDeviceData p=point(t,55.25,-37.5,0,20);
        String payload=Transfer.payload("00123",p);
        expect(payload.equals("id=00123&timestamp=1754500000123&lat=55.25&lon=-37.5&source=findtag&batt=0&accuracy=20"));
        expect(!payload.contains("fake-key"));
        expect(!Transfer.payload("01",point(t,10,20,110,-1)).contains("batt"));
        expect(!Transfer.payload("01",point(t,10,20,null,null)).contains("accuracy"));
        TagDeviceData better=point(t,55.27,-37.51,100,2);
        TagDeviceData newer=point(t+500,0,80,40,9);
        List<TagDeviceData> fixes=Arrays.asList(newer,p,better,p,newer,
                point(t+500000,10,12,null,null),point(t,Double.NaN,30,1,1),
                point(t+1,0,0,4,0),point(t+100,10,-181,1,1),point(t+101,91,20,1,1),
                point(t+105,40,Double.POSITIVE_INFINITY,null,null),point(t/1000,10,15,2,2),
                new TagDeviceData(new TagDeviceKey("other"),t+10,1,1,1,1,true));
        expect(Transfer.select(fixes,tag,0,t).equals(Collections.singletonList(newer)));
        List<TagDeviceData> toSend=Transfer.select(fixes,tag,t-1,t);
        expect(toSend.equals(Arrays.asList(better,newer)));
        expect(Transfer.select(fixes,tag,t,t).equals(Collections.singletonList(newer)));
        expect(Transfer.select(fixes,tag,t+500,t).isEmpty());
        expect(Transfer.select(fixes,new TagDeviceKey("unknown"),0,t).isEmpty());
        expect(Transfer.select(Collections.emptyList(),tag,0,t).isEmpty());
        expect(new TagDeviceDataQuery(tag,TagDeviceDataPreset.LATEST).getDeviceKey().getDeviceKey().equals("fake-key-1"));
        long[] ok={t-1};
        try {
            Transfer.deliver(toSend,x->{if(x==newer)throw new IOException();},v->ok[0]=v);
            throw new AssertionError();
        } catch(IOException expected) {expect(ok[0]==t);}
        int n=Transfer.deliver(Transfer.select(fixes,tag,ok[0],t),x->{},v->ok[0]=v);
        expect(n==1 && ok[0]==t+500);
        // Loopback HTTPS with an ephemeral, explicitly trusted test CA. No live server is called.
        KeyStore store=KeyStore.getInstance("PKCS12");
        try(InputStream f=Files.newInputStream(Paths.get(args[0]))) {store.load(f,"testing".toCharArray());}
        KeyManagerFactory keys=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store,"testing".toCharArray());
        TrustManagerFactory trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        SSLContext ssl=SSLContext.getInstance("TLS");
        ssl.init(keys.getKeyManagers(),trust.getTrustManagers(),new SecureRandom());
        HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        HttpsServer server=HttpsServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.setHttpsConfigurator(new HttpsConfigurator(ssl));
        AtomicInteger hits=new AtomicInteger();
        List<String> seen=Collections.synchronizedList(new ArrayList<>());
        server.createContext("/",r->{
            hits.incrementAndGet();
            String body=new String(r.getRequestBody().readAllBytes(),StandardCharsets.US_ASCII);
            seen.add(r.getRequestMethod()+" "+r.getRequestURI()+" "+body);
            int code=200;
            switch(r.getRequestURI().getPath()){
                case "/bad":code=400;break;
                case "/redirect":code=302;r.getResponseHeaders().set("Location","/");break;
                case "/html":r.getResponseHeaders().set("Content-Type","text/html");break;
                case "/down":code=503;break;
            }
            r.sendResponseHeaders(code,-1);r.close();
        });
        server.start();
        try {
            String base="https://127.0.0.1:"+server.getAddress().getPort();
            Transfer.send(base,"00123",p,false);
            Transfer.send(base+"/osmand","00123",p,true);
            expect(seen.get(0).equals("POST / "+payload));
            expect(seen.get(1).equals("GET /osmand?"+payload+" "));
            for(String suffix:new String[]{"/bad","/redirect","/html","/down"}){
                try {Transfer.send(base+suffix,"00123",p,false);throw new AssertionError();}
                catch(Transfer.Rejected ex){checks++;}
            }
            expect(hits.get()==6);
        } finally {server.stop(0);}
        System.out.println("OK: "+checks+" checks, including six HTTPS requests on loopback.");
    }
}
