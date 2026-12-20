package android.util;
public final class Base64 {
    public static String encodeToString(byte[] data,int flags) {
        var enc=(flags&8)!=0?java.util.Base64.getUrlEncoder():java.util.Base64.getEncoder();
        if((flags&1)!=0)enc=enc.withoutPadding();
        String text=enc.encodeToString(data);
        if((flags&2)!=0)return text;
        StringBuilder out=new StringBuilder();
        for(int i=0;i<text.length();i+=76)
            out.append(text,i,Math.min(text.length(),i+76)).append((flags&4)!=0?"\r\n":"\n");
        return out.toString();
    }
    public static byte[] decode(String text,int flags){
        var dec=(flags&8)!=0?java.util.Base64.getUrlDecoder():java.util.Base64.getDecoder();
        return dec.decode(text.replaceAll("\\s",""));
    }
}
