package com.hyperlaunch.app;

import android.content.Context;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Date;

import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import io.github.muntashirakon.adb.AdbStream;

public class LocalAdbManager extends AbsAdbConnectionManager {

    private static LocalAdbManager instance;
    private final PrivateKey privateKey;
    private final Certificate certificate;

    public static synchronized LocalAdbManager getInstance(@NonNull Context context) throws Exception {
        if (instance == null) {
            instance = new LocalAdbManager(context.getApplicationContext());
        }
        return instance;
    }

    public static boolean hasSavedKeys(@NonNull Context context) {
        File dir = context.getApplicationContext().getFilesDir();
        File pk = new File(dir, "hl_adb.pk8");
        File cert = new File(dir, "hl_adb.crt");
        return pk.exists() && pk.length() > 0 && cert.exists() && cert.length() > 0;
    }

    private LocalAdbManager(@NonNull Context context) throws Exception {
        setApi(Build.VERSION.SDK_INT);
        File dir = context.getFilesDir();
        File pkFile = new File(dir, "hl_adb.pk8");
        File certFile = new File(dir, "hl_adb.crt");

        PrivateKey loadedPk = null;
        Certificate loadedCert = null;
        if (pkFile.exists() && pkFile.length() > 0 && certFile.exists() && certFile.length() > 0) {
            try {
                byte[] pkBytes = readAll(pkFile);
                byte[] certBytes = readAll(certFile);
                KeyFactory kf = KeyFactory.getInstance("RSA");
                loadedPk = kf.generatePrivate(new PKCS8EncodedKeySpec(pkBytes));
                CertificateFactory cf = CertificateFactory.getInstance("X.509");
                loadedCert = cf.generateCertificate(new ByteArrayInputStream(certBytes));
            } catch (Throwable ignored) {
                pkFile.delete();
                certFile.delete();
            }
        }

        if (loadedPk != null && loadedCert != null) {
            privateKey = loadedPk;
            certificate = loadedCert;
        } else {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048, new SecureRandom());
            KeyPair kp = kpg.generateKeyPair();
            privateKey = kp.getPrivate();

            long now = System.currentTimeMillis();
            Date notBefore = new Date(now - 86_400_000L);
            Date notAfter = new Date(now + 10L * 365L * 86_400_000L);
            X500Name dn = new X500Name("CN=HyperLaunch");
            BigInteger serial = BigInteger.valueOf(now);

            JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                    dn, serial, notBefore, notAfter, dn, kp.getPublic()
            );
            JcaX509ExtensionUtils extUtils = new JcaX509ExtensionUtils();
            builder.addExtension(
                    Extension.subjectKeyIdentifier,
                    false,
                    extUtils.createSubjectKeyIdentifier(kp.getPublic())
            );

            BouncyCastleProvider bc = new BouncyCastleProvider();
            ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA")
                    .setProvider(bc)
                    .build(privateKey);
            X509CertificateHolder holder = builder.build(signer);
            certificate = new JcaX509CertificateConverter()
                    .setProvider(bc)
                    .getCertificate(holder);

            writeAll(pkFile, privateKey.getEncoded());
            writeAll(certFile, certificate.getEncoded());
        }
    }

    @NonNull
    @Override
    protected PrivateKey getPrivateKey() {
        return privateKey;
    }

    @NonNull
    @Override
    protected Certificate getCertificate() {
        return certificate;
    }

    @NonNull
    @Override
    protected String getDeviceName() {
        return "HyperLaunch";
    }

    private void safeDisconnect() {
        try {
            getClass().getMethod("disconnect").invoke(this);
            return;
        } catch (Throwable ignored) {
        }
        try {
            getClass().getMethod("close").invoke(this);
        } catch (Throwable ignored) {
        }
    }

    private static boolean inRange1to65535(int p) {
        return p >= 1 && p <= 65535;
    }

    private int readSysTlsPort() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            String val = (String) get.invoke(null, "service.adb.tls.port", "-1");
            int p = Integer.parseInt(val.trim());
            return inRange1to65535(p) ? p : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private int pollSysTlsPort(int maxChecks) {
        for (int i = 0; i < maxChecks; i++) {
            int p = readSysTlsPort();
            if (p > 0) return p;
            try {
                Thread.sleep(400L);
            } catch (Throwable ignored) {
                break;
            }
        }
        return -1;
    }

    private void ensureConnectedOrThrow(@NonNull Context context, @Nullable Integer devicePort, boolean afterPair) throws Exception {
        try {
            if (devicePort != null && inRange1to65535(devicePort)) {
                connect("127.0.0.1", devicePort);
            } else {
                int sysPort = pollSysTlsPort(5);
                if (sysPort > 0) {
                    try {
                        connect("127.0.0.1", sysPort);
                    } catch (Throwable ignored) {
                    }
                }
                if (!isConnected()) {
                    autoConnect(context, 4500);
                }
            }
            if (!isConnected()) {
                throw new IllegalStateException("ADB socket not connected");
            }
        } catch (Throwable err) {
            if (afterPair && (devicePort == null || !inRange1to65535(devicePort))) {
                throw new IllegalStateException(
                        "PAIRED OK! Open HyperLaunch, tap 1-Click Start & enter the 5-digit DevicePort.",
                        err
                );
            }
            if (err instanceof Exception) throw (Exception) err;
            throw new IllegalStateException(err);
        }
    }

    public synchronized String pairAndStartShizuku(
            @NonNull Context context,
            @Nullable Integer devicePort,
            int pairPort,
            @NonNull String code
    ) throws Exception {
        if (!inRange1to65535(pairPort)) {
            throw new IllegalArgumentException("Invalid pair port: " + pairPort);
        }
        safeDisconnect();
        try {
            boolean paired = pair("127.0.0.1", pairPort, code);
            if (!paired) {
                throw new IllegalStateException("Pairing returned false");
            }
            ensureConnectedOrThrow(context, devicePort, true);
            return bootstrapPermissionsAndShizuku(context.getPackageName());
        } finally {
            safeDisconnect();
        }
    }

    public synchronized String oneClickStartShizuku(
            @NonNull Context context,
            @Nullable Integer devicePort
    ) throws Exception {
        safeDisconnect();
        try {
            ensureConnectedOrThrow(context, devicePort, false);
            return bootstrapPermissionsAndShizuku(context.getPackageName());
        } finally {
            safeDisconnect();
        }
    }

    public synchronized boolean tryEmergencyDisplayReset(@NonNull Context context) {
        if (!hasSavedKeys(context)) return false;
        safeDisconnect();
        try {
            int sysPort = readSysTlsPort();
            if (sysPort > 0) {
                try {
                    connect("127.0.0.1", sysPort);
                } catch (Throwable ignored) {
                }
            }
            if (!isConnected()) {
                autoConnect(context, 3000);
            }
            if (!isConnected()) return false;
            runShellScript(
                    "wm size reset; wm density reset; " +
                    "settings put global window_animation_scale 1.0; " +
                    "settings put global transition_animation_scale 1.0; " +
                    "settings put global animator_duration_scale 1.0; " +
                    "settings put global disable_window_blurs 0; " +
                    "settings put global accessibility_reduce_transparency 0"
            );
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            safeDisconnect();
        }
    }

    private String bootstrapPermissionsAndShizuku(@NonNull String ourPkg) throws Exception {
        String shizukuPkg = ShizukuBridge.SHIZUKU_PKG;
        String script =
                "settings put global adb_allowed_connection_time 0 2>/dev/null\n" +
                "pm grant " + ourPkg + " android.permission.WRITE_SECURE_SETTINGS 2>/dev/null\n" +
                "appops set " + ourPkg + " SYSTEM_ALERT_WINDOW allow 2>/dev/null\n" +
                "appops set " + ourPkg + " GET_USAGE_STATS allow 2>/dev/null\n" +
                "for p in " + ourPkg + " " + shizukuPkg + "; do\n" +
                "  dumpsys deviceidle whitelist +$p 2>/dev/null\n" +
                "  appops set $p RUN_IN_BACKGROUND allow 2>/dev/null\n" +
                "  appops set $p RUN_ANY_IN_BACKGROUND allow 2>/dev/null\n" +
                "  appops set $p AUTO_START allow 2>/dev/null\n" +
                "  am set-standby-bucket $p active 2>/dev/null\n" +
                "done\n" +
                "P=$(pm path " + shizukuPkg + " | head -n 1 | tr -d '\\r' | sed 's/package://')\n" +
                "if [ -z \"$P\" ]; then echo SHIZUKU_NOT_INSTALLED; exit 2; fi\n" +
                "APK=$(dirname \"$P\")\n" +
                "LIB=$(ls \"$APK\"/lib/*/libshizuku.so 2>/dev/null | head -n 1)\n" +
                "if [ -n \"$LIB\" ]; then \"$LIB\" </dev/null; else sh /sdcard/Android/data/" + shizukuPkg + "/start.sh </dev/null; fi\n" +
                "sleep 1\n" +
                "pgrep -f shizuku_server || echo done";
        return runShellScript(script);
    }

    public String runShellScript(@NonNull String script) throws Exception {
        if (!isConnected()) {
            throw new IllegalStateException("ADB is not connected");
        }
        AdbStream stream = openStream("shell:");
        final StringBuilder out = new StringBuilder();
        Thread reader = new Thread(() -> {
            try {
                InputStream is = stream.openInputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) != -1) {
                    if (out.length() < 16384) {
                        out.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                    }
                }
            } catch (Throwable ignored) {
            }
        });
        reader.start();

        try {
            OutputStream os = stream.openOutputStream();
            os.write((script + "\nexit\n").getBytes(StandardCharsets.UTF_8));
            os.flush();
            reader.join(12_000L);
        } finally {
            try {
                stream.close();
            } catch (Throwable ignored) {
            }
        }
        return out.toString().trim();
    }

    private static byte[] readAll(File f) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
        }
        return bos.toByteArray();
    }

    private static void writeAll(File f, byte[] data) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        }
    }
}
