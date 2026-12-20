package android.security.keystore;

import java.security.spec.AlgorithmParameterSpec;

public record KeyGenParameterSpec(String alias,int purposes,int bits,String[] modes,
                                   String[] paddings) implements AlgorithmParameterSpec {
    public static final class Builder {
        private final String label;
        private final int purposes;
        private String[] modes={}, paddings={};
        private int bits=256;
        public Builder(String alias,int purposes){this.label=alias;this.purposes=purposes;}
        public Builder setKeySize(int size){bits=size;return this;}
        public Builder setBlockModes(String... names){modes=names.clone();return this;}
        public Builder setEncryptionPaddings(String... names){paddings=names.clone();return this;}
        public KeyGenParameterSpec build(){return new KeyGenParameterSpec(label,purposes,bits,modes,paddings);}
    }
}
