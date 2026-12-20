package android.security.keystore;

import java.security.*;
import java.security.cert.Certificate;
import java.security.spec.AlgorithmParameterSpec;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.io.*;
import javax.crypto.*;

/**
 * Process-local SDK session. The JDK performs key generation and all cipher operations.
 * No disk keystore, migration of Android credentials, or persistent session export.
 */
public final class SessionProvider extends Provider {
    private static final Map<String,SecretKey> session=new ConcurrentHashMap<>();
    private static final Date created=new Date();
    public SessionProvider(){
        super("AndroidKeyStore","1.0","Process-scoped FindTag credentials for Linux");
        put("KeyStore.AndroidKeyStore",Store.class.getName());
        put("KeyGenerator.AES",Generator.class.getName());
    }
    public static final class Generator extends KeyGeneratorSpi {
        private String label;
        private KeyGenerator delegate;
        protected void engineInit(SecureRandom r){throw new InvalidParameterException();}
        protected void engineInit(int n,SecureRandom r){throw new InvalidParameterException();}
        protected void engineInit(AlgorithmParameterSpec input,SecureRandom r) throws InvalidAlgorithmParameterException {
            if (!(input instanceof KeyGenParameterSpec s) || s.bits()!=256 || s.purposes()!=3 ||
                !Arrays.equals(s.modes(),new String[]{"GCM"}) ||
                !Arrays.equals(s.paddings(),new String[]{"NoPadding"}))
                throw new InvalidAlgorithmParameterException("Unexpected session key configuration");
            label=s.alias();
            try {delegate=KeyGenerator.getInstance("AES","SunJCE");}
            catch(GeneralSecurityException e){throw new ProviderException(e);}
            delegate.init(s.bits(),r);
        }
        protected SecretKey engineGenerateKey(){
            SecretKey key=delegate.generateKey();
            session.put(label,key);
            return key;
        }
    }
    public static final class Store extends KeyStoreSpi {
        public void engineLoad(InputStream in,char[] password) throws IOException {
            if(in!=null)throw new IOException("Session is memory-only");
        }
        public void engineStore(OutputStream out,char[] password) throws IOException {throw new IOException("Session is memory-only");}
        public Key engineGetKey(String name,char[] password){return session.get(name);}
        public Certificate[] engineGetCertificateChain(String a){return null;}
        public Certificate engineGetCertificate(String a){return null;}
        public Date engineGetCreationDate(String a){return session.containsKey(a)?new Date(created.getTime()):null;}
        public void engineSetKeyEntry(String a,Key k,char[] p,Certificate[] c) throws KeyStoreException {throw new KeyStoreException();}
        public void engineSetKeyEntry(String a,byte[] k,Certificate[] c) throws KeyStoreException {throw new KeyStoreException();}
        public void engineSetCertificateEntry(String a,Certificate c) throws KeyStoreException {throw new KeyStoreException();}
        public void engineDeleteEntry(String a){session.remove(a);}
        public Enumeration<String> engineAliases(){return Collections.enumeration(session.keySet());}
        public boolean engineContainsAlias(String a){return session.containsKey(a);}
        public int engineSize(){return session.size();}
        public boolean engineIsKeyEntry(String a){return session.containsKey(a);}
        public boolean engineIsCertificateEntry(String a){return false;}
        public String engineGetCertificateAlias(Certificate c){return null;}
    }
}
