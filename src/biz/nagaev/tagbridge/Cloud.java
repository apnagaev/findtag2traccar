package biz.nagaev.tagbridge;

import android.content.Context;
import android.security.keystore.SessionProvider;
import com.mytag.sdk.*;
import java.net.HttpURLConnection;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.charset.StandardCharsets;

final class Cloud {
    record Tag(String ref, String label, TagDeviceKey key) {}
    static final class Error extends Exception {
        final String code;
        Error(String reason){super(reason); code=reason;}
        Error(TagError f){this(f.getCode().matches("[a-zA-Z0-9_-]{1,60}")?f.getCode():"sdkError");}
    }
    private final Path credentials;
    private TagAccount account;
    private long loginAfter;
    private int failedLogins;
    Cloud(Path path) throws Exception {
        credentials=path;
        HttpURLConnection.setFollowRedirects(false);
        Security.addProvider(new SessionProvider());
        TagError e=TagSdk.initialize(new Context(),
                new TagSdkConfig(TagIntegrationMode.OFFICIAL,null,30000,null,false));
        if(e!=null)throw new Error(e);
    }

    interface Request<T>{ void submit(TagCallback<T> cb); }
    private static <T> T call(Request<T> request) throws Exception {
        CompletableFuture<T> promise=new CompletableFuture<>();
        request.submit(new TagCallback<>(){
            public void onSuccess(T value){promise.complete(value);}
            public void onFailure(TagError error){promise.completeExceptionally(new Error(error));}
        });
        try {return promise.get(75,TimeUnit.SECONDS);}
        catch(ExecutionException e){if(e.getCause() instanceof Error error)throw error;throw e;}
        catch(TimeoutException e){throw new Error("sdkTimeout");}
    }

    private void login() throws Exception {
        if(account!=null)return;
        if(System.currentTimeMillis()<loginAfter)throw new Error("loginCooldown");
        List<String> lines=Files.readAllLines(credentials,StandardCharsets.UTF_8);
        if(lines.size()!=2 || lines.get(0).isBlank() || lines.get(1).isEmpty())throw new Error("invalidCredentialsFile");
        try {
            TagLoginRequest req=new TagLoginRequest(lines.get(0).trim(),lines.get(1));
            account=call(cb->TagSdk.login(req,cb));
            if(account==null || account.getAccountId().isBlank()) {account=null;throw new Error("noAccount");}
            failedLogins=0;
        } catch(Error e) {
            failedLogins++;
            long cooldown="authenticationFailed".equals(e.code)?1800:Math.min(1800,120L << Math.min(failedLogins,4));
            loginAfter=System.currentTimeMillis()+cooldown*1000;
            throw e;
        }
    }

    private <T> T session(Request<T> request) throws Exception {
        login();
        try {return call(request);}
        catch(Error e){
            if(e.code.equals("authenticationFailed")){
                // Wait until the next cycle, never loop on an invalid account.
                account=null;
                TagSdk.logout();
                loginAfter=System.currentTimeMillis()+120000;
            }
            throw e;
        }
    }

    static String digest(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        }catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }

    Map<String,Tag> devices() throws Exception {
        List<TagDeviceInfo> list=session(TagSdk::getDeviceList);
        Map<String,Tag> result=new LinkedHashMap<>();
        for(TagDeviceInfo d:list){
            if(d==null || d.getPrimaryDeviceKey()==null || d.getPrimaryDeviceKey().getDeviceKey().isBlank())
                continue;
            String ref=digest(account.getAccountId()+"\n"+d.getPrimaryDeviceKey().getDeviceKey());
            String name=Objects.toString(d.getDeviceName(),"Метка").replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]"," ");
            if(name.length()>80)name=name.substring(0,80);
            String label=name+" ["+ref.substring(0,8)+"]"+("2".equals(d.getRelationshipType())?" (общая)":"");
            result.put(ref,new Tag(ref,label,d.getPrimaryDeviceKey()));
        }
        return result;
    }

    List<TagDeviceData> fixes(Tag tag,long after) throws Exception {
        TagDeviceDataPreset preset=after==0?TagDeviceDataPreset.LATEST:TagDeviceDataPreset.LAST_6_HOURS;
        List<TagDeviceData> raw=session(cb->TagSdk.getDeviceData(new TagDeviceDataQuery(tag.key(),preset),cb));
        if(after>0 && raw.isEmpty() && System.currentTimeMillis()-after>21600000L)
            raw=session(cb->TagSdk.getDeviceData(new TagDeviceDataQuery(tag.key(),TagDeviceDataPreset.LATEST),cb));
        return Transfer.select(raw,tag.key(),after,System.currentTimeMillis());
    }
}
