package com.gen5w.bridge.hu;

import android.content.Context;
import android.os.SystemClock;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.Security;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.security.auth.x500.X500Principal;

/**
 * What this head unit's crypto can do, for choosing Phase 2's authentication scheme
 * (docs/decisions/0006): the providers, whether the needed algorithms exist and work, which TLS
 * versions and cipher suites its SSLEngine offers (Android's tables say TLS 1.2 in SSLEngine only
 * from API 20), and whether the Android keystore makes and uses an EC key.
 *
 * Changes nothing outside the app: the one keystore entry it makes is the app's own and is deleted
 * at the end. Only on request (the screen's "Check crypto"); the result goes into the report.
 */
final class CryptoCheck {
    private CryptoCheck() {}

    static volatile String last = "";
    private static final String ALIAS = "gen5w-bridge-crypto-check";

    static void run(Context c) {
        StringBuilder b = new StringBuilder("[Crypto check]\n");
        long t0 = SystemClock.elapsedRealtime();
        b.append("providers:");
        for (Provider p : Security.getProviders()) b.append(' ').append(p.getName()).append(' ').append(p.getVersion());
        b.append('\n');

        b.append("listed: ");
        String[][] algs = {
                {"Cipher", "AES/GCM/NoPadding"}, {"Cipher", "AES/CBC/PKCS5Padding"}, {"Cipher", "ChaCha20/Poly1305/NoPadding"},
                {"Mac", "HmacSHA256"}, {"KeyAgreement", "ECDH"}, {"KeyPairGenerator", "EC"}, {"Signature", "SHA256withECDSA"},
                {"KeyGenerator", "AES"}, {"SecureRandom", "SHA1PRNG"}};
        for (int k = 0; k < algs.length; k++) b.append(k > 0 ? ", " : "").append(algs[k][1]).append(' ').append(listed(algs[k][0], algs[k][1]));
        b.append('\n');

        b.append("AES-GCM round trip: ").append(gcmRoundTrip()).append('\n');
        b.append("ECDH P-256 in software: ").append(ecdh()).append('\n');
        tls(b);
        keystore(c, b);
        b.append("took ").append(SystemClock.elapsedRealtime() - t0).append(" ms\n");
        last = b.toString();
        HLog.i("crypto check: done in " + (SystemClock.elapsedRealtime() - t0) + " ms (in the report)");
    }

    private static String listed(String type, String alg) {
        try {
            Provider p;
            if ("Cipher".equals(type)) p = Cipher.getInstance(alg).getProvider();
            else if ("Mac".equals(type)) p = Mac.getInstance(alg).getProvider();
            else if ("KeyAgreement".equals(type)) p = KeyAgreement.getInstance(alg).getProvider();
            else if ("KeyPairGenerator".equals(type)) p = KeyPairGenerator.getInstance(alg).getProvider();
            else if ("Signature".equals(type)) p = Signature.getInstance(alg).getProvider();
            else if ("KeyGenerator".equals(type)) p = KeyGenerator.getInstance(alg).getProvider();
            else p = SecureRandom.getInstance(alg).getProvider();
            return "yes (" + p.getName() + ")";
        } catch (Exception e) {
            return "no";
        }
    }

    private static String gcmRoundTrip() {
        try {
            KeyGenerator kg = KeyGenerator.getInstance("AES");
            kg.init(128);
            SecretKey key = kg.generateKey();
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            byte[] msg = "gen5w bridge".getBytes("UTF-8");
            Cipher enc = Cipher.getInstance("AES/GCM/NoPadding");
            enc.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            enc.updateAAD(new byte[] {1, 2, 3});
            byte[] ct = enc.doFinal(msg);
            Cipher dec = Cipher.getInstance("AES/GCM/NoPadding");
            dec.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            dec.updateAAD(new byte[] {1, 2, 3});
            boolean same = Arrays.equals(msg, dec.doFinal(ct));
            ct[0] ^= 1;
            boolean caught;
            try {
                Cipher bad = Cipher.getInstance("AES/GCM/NoPadding");
                bad.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
                bad.updateAAD(new byte[] {1, 2, 3});
                bad.doFinal(ct);
                caught = false;
            } catch (Exception e) {
                caught = true;
            }
            return (same ? "ok" : "WRONG") + ", tampering " + (caught ? "detected" : "NOT detected") + " (" + enc.getProvider().getName() + ")";
        } catch (Exception e) {
            return "failed: " + e;
        }
    }

    private static String ecdh() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair a = g.generateKeyPair();
            KeyPair b = g.generateKeyPair();
            KeyAgreement ka = KeyAgreement.getInstance("ECDH");
            ka.init(a.getPrivate());
            ka.doPhase(b.getPublic(), true);
            KeyAgreement kb = KeyAgreement.getInstance("ECDH");
            kb.init(b.getPrivate());
            kb.doPhase(a.getPublic(), true);
            return Arrays.equals(ka.generateSecret(), kb.generateSecret()) ? "ok (" + ka.getProvider().getName() + ")" : "WRONG: secrets differ";
        } catch (Exception e) {
            return "failed: " + e;
        }
    }

    private static void tls(StringBuilder b) {
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, null, null);
            b.append("TLS context: ").append(ctx.getProvider().getName()).append(", supported protocols ")
                    .append(Arrays.toString(ctx.getSupportedSSLParameters().getProtocols())).append('\n');
            SSLEngine e = ctx.createSSLEngine();
            b.append("SSLEngine protocols: supported ").append(Arrays.toString(e.getSupportedProtocols()))
                    .append(", enabled ").append(Arrays.toString(e.getEnabledProtocols())).append('\n');
            String[] suites = e.getSupportedCipherSuites();
            List<String> modern = new ArrayList<String>();
            for (String s : suites) {
                if (s.contains("ECDHE") || s.contains("PSK") || s.contains("GCM") || s.contains("CHACHA")) modern.add(s);
            }
            b.append("SSLEngine cipher suites: ").append(suites.length).append(" supported; ECDHE/PSK/GCM/ChaCha ones: ")
                    .append(modern).append('\n');
        } catch (Exception e) {
            b.append("TLS: failed: ").append(e).append('\n');
        }
        try {
            SSLContext.getInstance("TLSv1.2");
            b.append("SSLContext \"TLSv1.2\": available\n");
        } catch (Exception e) {
            b.append("SSLContext \"TLSv1.2\": not available\n");
        }
    }

    /**
     * An EC P-256 key in the Android keystore (KeyPairGeneratorSpec, API 18; EC from API 19), a
     * signature made and checked with it, then the entry deleted. Reflection: the app compiles
     * against the Android 4.1 library, which does not have KeyPairGeneratorSpec.
     */
    private static void keystore(Context c, StringBuilder b) {
        KeyStore ks;
        try {
            ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            b.append("AndroidKeyStore: opens, ").append(ks.size()).append(" entries of this app\n");
        } catch (Exception e) {
            b.append("AndroidKeyStore: not usable: ").append(e).append('\n');
            return;
        }
        try {
            long t0 = SystemClock.elapsedRealtime();
            KeyPairGenerator g;
            String how;
            try {
                g = KeyPairGenerator.getInstance("EC", "AndroidKeyStore");
                how = "KeyPairGenerator EC";
            } catch (Exception e) {
                g = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
                how = "KeyPairGenerator RSA with key type EC";
            }
            Class<?> bc = Class.forName("android.security.KeyPairGeneratorSpec$Builder");
            Object bld = bc.getConstructor(Context.class).newInstance(c);
            bc.getMethod("setAlias", String.class).invoke(bld, ALIAS);
            bc.getMethod("setKeyType", String.class).invoke(bld, "EC");
            bc.getMethod("setKeySize", int.class).invoke(bld, Integer.valueOf(256));
            bc.getMethod("setSubject", X500Principal.class).invoke(bld, new X500Principal("CN=Gen5W Bridge crypto check"));
            bc.getMethod("setSerialNumber", BigInteger.class).invoke(bld, BigInteger.ONE);
            Date now = new Date();
            bc.getMethod("setStartDate", Date.class).invoke(bld, now);
            bc.getMethod("setEndDate", Date.class).invoke(bld, new Date(now.getTime() + 365L * 24 * 3600 * 1000));
            g.initialize((AlgorithmParameterSpec) bc.getMethod("build").invoke(bld));
            KeyPair kp = g.generateKeyPair();
            b.append("keystore EC P-256 key: made in ").append(SystemClock.elapsedRealtime() - t0).append(" ms (").append(how)
                    .append("), private key class ").append(kp.getPrivate().getClass().getName()).append('\n');
            byte[] msg = "gen5w bridge".getBytes("UTF-8");
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(kp.getPrivate());
            s.update(msg);
            byte[] sig = s.sign();
            Signature v = Signature.getInstance("SHA256withECDSA");
            v.initVerify(kp.getPublic());
            v.update(msg);
            b.append("keystore signature: ").append(v.verify(sig) ? "made and verified" : "DOES NOT VERIFY").append('\n');
            Certificate cert = ks.getCertificate(ALIAS);
            b.append("keystore certificate: ").append(cert == null ? "none" : cert.getType() + ", "
                    + ((java.security.cert.X509Certificate) cert).getSigAlgName()).append('\n');
            try {
                KeyAgreement ka = KeyAgreement.getInstance("ECDH");
                ka.init(kp.getPrivate());
                b.append("keystore key for ECDH: accepted\n");
            } catch (Exception e) {
                b.append("keystore key for ECDH: refused (").append(e.getClass().getSimpleName()).append(")\n");
            }
        } catch (Exception e) {
            b.append("keystore EC key: failed: ").append(e).append(e.getCause() == null ? "" : " / " + e.getCause()).append('\n');
        } finally {
            try {
                if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS);
                b.append("keystore test entry: ").append(ks.containsAlias(ALIAS) ? "STILL THERE" : "deleted").append('\n');
            } catch (Exception e) {
                b.append("keystore test entry: delete failed: ").append(e).append('\n');
            }
        }
    }
}
