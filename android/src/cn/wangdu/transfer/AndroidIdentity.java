package cn.wangdu.transfer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.security.*;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Date;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.security.auth.x500.X500Principal;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.x509.X509V3CertificateGenerator;

/** One local TLS identity per hosting session; neither key nor certificate is persisted. */
final class AndroidIdentity {
    final SSLContext context;
    final X509Certificate certificate;

    AndroidIdentity() throws GeneralSecurityException, IOException {
        this(System.currentTimeMillis());
    }
    AndroidIdentity(long now) throws GeneralSecurityException, IOException {
        SecureRandom random = new SecureRandom();
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048, random);
        KeyPair keyPair = generator.generateKeyPair();
        certificate = certificate(keyPair, now, random);

        // Use a standard JCA key with the platform TLS provider, rather than asking it
        // to sign the handshake through a device-dependent AndroidKeyStore key handle.
        char[] password = new char[0];
        KeyStore identity = KeyStore.getInstance("PKCS12");
        identity.load(null, password);
        identity.setKeyEntry("wangdu-local-tls", keyPair.getPrivate(), password, new Certificate[]{certificate});
        KeyManagerFactory manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        manager.init(identity, password);
        context = SSLContext.getInstance("TLS");
        context.init(manager.getKeyManagers(), null, random);
    }
    @SuppressWarnings("deprecation") // Certificate builder available in the existing bcprov dependency.
    private static X509Certificate certificate(KeyPair keyPair, long now, SecureRandom random) throws GeneralSecurityException {
        X500Principal subject = new X500Principal("CN=Wangdu Local Transfer");
        X509V3CertificateGenerator builder = new X509V3CertificateGenerator();
        builder.setSerialNumber(new BigInteger(128, random).setBit(127));
        builder.setIssuerDN(subject);
        builder.setSubjectDN(subject);
        builder.setPublicKey(keyPair.getPublic());
        builder.setNotBefore(new Date(now - 86400000L));
        builder.setNotAfter(new Date(now + 7L * 86400000L));
        builder.setSignatureAlgorithm("SHA256withRSA");
        builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature));
        X509Certificate signed = builder.generate(keyPair.getPrivate(), random);
        return (X509Certificate)CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(signed.getEncoded()));
    }
}