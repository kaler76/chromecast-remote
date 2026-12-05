package it.falleti.ccremote.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Identità client: chiave RSA 2048 + certificato autofirmato, salvati in un PKCS#12 privato dell'app.
 * Il TV memorizza questo certificato al pairing: cambiarlo obbliga a rifare l'abbinamento.
 */
public final class CertManager {

    private static final String ALIAS = "client";
    private static final char[] PWD = "ccremote".toCharArray();

    private final File file;
    private KeyStore keyStore;

    public CertManager(File file) {
        this.file = file;
    }

    public synchronized void ensure() throws Exception {
        if (keyStore != null) return;
        KeyStore ks = KeyStore.getInstance("PKCS12");
        if (file.exists()) {
            try (InputStream in = new FileInputStream(file)) {
                ks.load(in, PWD);
            }
            if (ks.isKeyEntry(ALIAS)) {
                keyStore = ks;
                return;
            }
        }
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();
        X509Certificate cert = selfSigned(kp, "atvremote");
        ks = KeyStore.getInstance("PKCS12");
        ks.load(null, PWD);
        ks.setKeyEntry(ALIAS, kp.getPrivate(), PWD, new Certificate[]{cert});
        File tmp = new File(file.getPath() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            ks.store(out, PWD);
        }
        if (!tmp.renameTo(file)) throw new IllegalStateException("Impossibile salvare il certificato");
        keyStore = ks;
    }

    /** Elimina l'identità: al prossimo avvio verrà generato un nuovo certificato (serve un nuovo pairing). */
    public synchronized void reset() {
        keyStore = null;
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    public synchronized X509Certificate certificate() throws Exception {
        ensure();
        return (X509Certificate) keyStore.getCertificate(ALIAS);
    }

    public synchronized SSLContext sslContext() throws Exception {
        ensure();
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, PWD);
        // Il TV usa un certificato autofirmato: nessuna CA da verificare, come i telecomandi ufficiali.
        TrustManager[] trustAll = {new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] c, String a) {}
            @Override public void checkServerTrusted(X509Certificate[] c, String a) {}
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), trustAll, new SecureRandom());
        return ctx;
    }

    // ---------------------------------------------------------------- DER minimale X.509 v3

    private static final byte[] SHA256_RSA_ALG = {
            0x30, 0x0D, 0x06, 0x09, 0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 0x01, 0x01, 0x0B, 0x05, 0x00};

    static X509Certificate selfSigned(KeyPair kp, String cn) throws Exception {
        byte[] name = seq(set(seq(cat(new byte[]{0x06, 0x03, 0x55, 0x04, 0x03}, tlv(0x0C, cn.getBytes(StandardCharsets.UTF_8))))));
        long now = System.currentTimeMillis();
        byte[] validity = seq(cat(utcTime(new Date(now - 86_400_000L)), utcTime(new Date(now + 10L * 365 * 86_400_000L))));
        byte[] serial = tlv(0x02, new BigInteger(63, new SecureRandom()).add(BigInteger.ONE).toByteArray());
        byte[] version = tlv(0xA0, tlv(0x02, new byte[]{2}));
        byte[] tbs = seq(cat(version, serial, SHA256_RSA_ALG, name, validity, name, kp.getPublic().getEncoded()));

        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] s = sig.sign();
        byte[] bitString = new byte[s.length + 1];
        System.arraycopy(s, 0, bitString, 1, s.length);

        byte[] der = seq(cat(tbs, SHA256_RSA_ALG, tlv(0x03, bitString)));
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
    }

    private static byte[] utcTime(Date d) {
        SimpleDateFormat f = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return tlv(0x17, f.format(d).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] seq(byte[] c) { return tlv(0x30, c); }

    private static byte[] set(byte[] c) { return tlv(0x31, c); }

    private static byte[] tlv(int tag, byte[] content) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tag);
        int len = content.length;
        if (len < 0x80) {
            o.write(len);
        } else if (len < 0x100) {
            o.write(0x81);
            o.write(len);
        } else if (len < 0x10000) {
            o.write(0x82);
            o.write(len >> 8);
            o.write(len & 0xFF);
        } else {
            o.write(0x83);
            o.write(len >> 16);
            o.write((len >> 8) & 0xFF);
            o.write(len & 0xFF);
        }
        o.write(content, 0, content.length);
        return o.toByteArray();
    }

    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }
}
