import com.android.apksig.ApkSigner;
import java.io.File;
import java.io.FileInputStream;
import java.nio.file.Files;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

// signs apk using cached com.android.tools.build:apksig library
public class ApkSignHelper {
    public static void main(String[] args) throws Exception {
        if (args.length != 5) {
            throw new IllegalArgumentException("usage: ks passFile alias inApk outApk");
        }
        String ksPath = args[0];
        char[] pass = Files.readString(new File(args[1]).toPath()).trim().toCharArray();
        String alias = args[2];
        File inApk = new File(args[3]);
        File outApk = new File(args[4]);

        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (FileInputStream fis = new FileInputStream(ksPath)) {
            ks.load(fis, pass);
        }
        PrivateKey key = (PrivateKey) ks.getKey(alias, pass);
        Certificate[] chain = ks.getCertificateChain(alias);
        List<X509Certificate> certs = new ArrayList<>();
        for (Certificate c : chain) {
            certs.add((X509Certificate) c);
        }

        ApkSigner.SignerConfig signer = new ApkSigner.SignerConfig.Builder(alias, key, certs).build();
        new ApkSigner.Builder(Collections.singletonList(signer))
            .setInputApk(inApk)
            .setOutputApk(outApk)
            .setMinSdkVersion(29)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
            .sign();
    }
}
