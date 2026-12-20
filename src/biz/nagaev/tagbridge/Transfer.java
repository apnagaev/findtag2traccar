package biz.nagaev.tagbridge;

import com.mytag.sdk.TagDeviceData;
import com.mytag.sdk.TagDeviceKey;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import javax.net.ssl.HttpsURLConnection;

/** Cloud fixes only. No fallback to the phone position or to the current time. */
final class Transfer {
    static boolean validId(String id) { return id != null && id.matches("[a-zA-Z0-9_-]{1,64}"); }

    static String endpoint(String input) {
        URI uri = URI.create(input.trim());
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null ||
                uri.getRawUserInfo()!=null || uri.getRawQuery()!=null || uri.getRawFragment()!=null ||
                uri.getPort()==0 || uri.getPort()>65535 || uri.getRawAuthority().endsWith(":"))
            throw new IllegalArgumentException("Invalid endpoint");
        return uri.toASCIIString() + (uri.getRawPath().isEmpty()?"/":"");
    }

    private static int accuracyRank(TagDeviceData p) {
        Integer m=p.getAccuracyLevel();
        return m==null || m<=0 ? Integer.MAX_VALUE : m;
    }

    static List<TagDeviceData> select(List<TagDeviceData> fixes, TagDeviceKey key,
                                      long after, long now) {
        TreeMap<Long, TagDeviceData> ordered=new TreeMap<>();
        for (TagDeviceData p:fixes) {
            if (p==null || p.getDeviceKey()==null ||
                    !key.getDeviceKey().equals(p.getDeviceKey().getDeviceKey())) continue;
            long time=p.getCollectionTimeMs();
            double lat=p.getLatitude(), lon=p.getLongitude();
            if (time<=after || time<946684800000L || time>now+5*60_000L ||
                    !Double.isFinite(lat) || !Double.isFinite(lon) ||
                    Math.abs(lat)>90 || Math.abs(lon)>180 || (lat==0 && lon==0)) continue;
            TagDeviceData other=ordered.get(time);
            if (other==null || accuracyRank(p)<accuracyRank(other)) ordered.put(time,p);
        }
        // LATEST can return several observations for different keys of the same item.
        if (after==0 && !ordered.isEmpty()) return java.util.Collections.singletonList(ordered.lastEntry().getValue());
        return new ArrayList<>(ordered.values());
    }

    static String payload(String id,TagDeviceData fix) {
        if (!validId(id)) throw new IllegalArgumentException("Invalid id");
        StringBuilder form=new StringBuilder("id=").append(id)
                .append("&timestamp=").append(fix.getCollectionTimeMs())
                .append("&lat=").append(fix.getLatitude())
                .append("&lon=").append(fix.getLongitude())
                .append("&source=findtag");
        Integer battery=fix.getBatteryLevel(), meters=fix.getAccuracyLevel();
        if (battery!=null && battery>=0 && battery<=100) form.append("&batt=").append(battery);
        if (meters!=null && meters>0) form.append("&accuracy=").append(meters);
        return form.toString();
    }

    interface Sink { void send(TagDeviceData fix) throws IOException; }
    interface Checkpoint { void set(long ms) throws IOException; }
    static int deliver(List<TagDeviceData> sorted,Sink send,Checkpoint save) throws IOException {
        int count=0;
        for (TagDeviceData fix: sorted) {
            send.send(fix);
            save.set(fix.getCollectionTimeMs());
            count++;
        }
        return count;
    }

    static final class Rejected extends IOException {
        final int code;
        Rejected(int code) { this.code=code; }
    }

    static void send(String target, String id, TagDeviceData point, boolean queryMode) throws IOException {
        String data=payload(id,point);
        URL url=new URL(endpoint(target)+(queryMode ? "?"+data : ""));
        HttpsURLConnection http=(HttpsURLConnection)url.openConnection();
        try {
            http.setInstanceFollowRedirects(false);
            http.setConnectTimeout(12000);
            http.setReadTimeout(15000);
            http.setUseCaches(false);
            http.setRequestProperty("Cache-Control","no-store");
            if (!queryMode) {
                byte[] bytes=data.getBytes(StandardCharsets.US_ASCII);
                http.setRequestMethod("POST");
                http.setRequestProperty("Content-Type","application/x-www-form-urlencoded");
                http.setDoOutput(true);
                http.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream os=http.getOutputStream()) { os.write(bytes); }
            }
            int code=http.getResponseCode();
            String type=http.getContentType();
            if (code<200 || code>=300 || (type!=null && type.toLowerCase(java.util.Locale.ROOT).contains("text/html")))
                throw new Rejected(code);
        } finally {
            http.disconnect();
        }
    }
}
