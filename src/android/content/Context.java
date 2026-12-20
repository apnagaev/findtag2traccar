package android.content;

import java.io.File;
import java.nio.file.Files;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import android.content.pm.PackageManager;

/** Only the server-side account and location methods of the SDK are used. */
public class Context {
    private final Map<String,Preferences> prefs=new ConcurrentHashMap<>();
    private final File tmp;
    public Context() throws IOException {tmp=Files.createTempDirectory("ft-").toFile();}
    public Context getApplicationContext(){return this;}
    public File getCacheDir(){return tmp;}
    public File getNoBackupFilesDir(){return tmp;}
    public SharedPreferences getSharedPreferences(String name,int mode){
        return prefs.computeIfAbsent(name,k->new Preferences());
    }
    public Object getSystemService(String key){return null;}
    public int checkSelfPermission(String name){return -1;}
    public PackageManager getPackageManager(){return new PackageManager();}
    public Intent registerReceiver(BroadcastReceiver r,IntentFilter f){return null;}
    public Intent registerReceiver(BroadcastReceiver r,IntentFilter f,int flags){return null;}
    public void unregisterReceiver(BroadcastReceiver r){}

    private static final class Preferences implements SharedPreferences {
        final Map<String,String> values=new HashMap<>();
        public synchronized String getString(String k,String def){return values.getOrDefault(k,def);}
        public Editor edit(){
            return new Editor(){
                final Map<String,String> changes=new HashMap<>();
                public Editor putString(String k,String v){changes.put(k,v);return this;}
                public Editor remove(String k){changes.put(k,null);return this;}
                public boolean commit(){
                    synchronized(Preferences.this) {
                        changes.forEach((k,v)->{if(v==null)values.remove(k);else values.put(k,v);});
                        changes.clear();
                    }
                    return true;
                }
            };
        }
    }
}
