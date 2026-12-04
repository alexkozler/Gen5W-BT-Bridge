import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Signs and checks an HMG-API mod folder, in the format HMG-API's installer reads (written here from
 * its documented format, so the build needs nothing of HMG-API's own):
 *
 *   META-HMGAPI/manifest.json  {"format":1,"id":..,"version":..,"uuid":..,"key":<base64 X.509 public key>,
 *                               "files":{"<path>":"<sha256 hex>",..}}  every file but META-HMGAPI/ and .disabled,
 *                               sorted by path
 *   META-HMGAPI/signature      base64 SHA256withECDSA (P-256, DER) over the manifest's exact bytes, and a newline
 *
 * The mod's UUID comes from the author's public key (SHA-256 of the encoded key, first 16 bytes, as a
 * version 8 UUID), so only the holder of the key can sign an update HMG-API accepts.
 *
 *   keygen <key file>            a new author key: <key file> (private, base64 PKCS#8) and <key file>.pub
 *   uuid <key file>              the UUID that key gives a mod
 *   sign <mod folder> <key file> writes META-HMGAPI/manifest.json and signature (id and version from mod.json)
 *   verify <mod folder> [uuid]   checks the signature, every file, the UUID, and mod.json's id and version
 */
public final class ModSign {
    static final String DIR = "META-HMGAPI";

    public static void main(String[] a) throws Exception {
        String cmd = a.length > 0 ? a[0] : "";
        if (cmd.equals("keygen") && a.length == 2) {
            keygen(new File(a[1]));
        } else if (cmd.equals("uuid") && a.length == 2) {
            System.out.println(uuid(publicOf(new File(a[1])).getEncoded()));
        } else if (cmd.equals("sign") && a.length == 3) {
            System.out.println(sign(new File(a[1]), new File(a[2])));
        } else if (cmd.equals("verify") && (a.length == 2 || a.length == 3)) {
            String why = verify(new File(a[1]), a.length == 3 ? a[2] : null);
            if (why != null) {
                System.err.println("mod signature check failed: " + why);
                System.exit(1);
            }
            System.out.println("mod signature ok");
        } else {
            System.err.println("usage: ModSign keygen <key> | uuid <key> | sign <mod> <key> | verify <mod> [uuid]");
            System.exit(2);
        }
    }

    static void keygen(File key) throws Exception {
        File pub = new File(key.getPath() + ".pub");
        if (key.exists() || pub.exists()) throw new IllegalStateException(key + " already exists: not replaced");
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        write(key, b64(kp.getPrivate().getEncoded()) + "\n");
        key.setReadable(false, false);
        key.setReadable(true, true);
        key.setWritable(false, false);
        key.setWritable(true, true);
        write(pub, b64(kp.getPublic().getEncoded()) + "\n");
        System.out.println("made " + key + " (back it up; never commit it), mod uuid " + uuid(kp.getPublic().getEncoded()));
    }

    static String uuid(byte[] publicKey) throws Exception {
        byte[] h = MessageDigest.getInstance("SHA-256").digest(publicKey);
        h[6] = (byte) ((h[6] & 0x0f) | 0x80);
        h[8] = (byte) ((h[8] & 0x3f) | 0x80);
        StringBuilder s = new StringBuilder(36);
        for (int i = 0; i < 16; i++) {
            if (i == 4 || i == 6 || i == 8 || i == 10) s.append('-');
            s.append(Character.forDigit(h[i] >> 4 & 15, 16)).append(Character.forDigit(h[i] & 15, 16));
        }
        return s.toString();
    }

    static PublicKey publicOf(File key) throws Exception {
        File pub = key.getName().endsWith(".pub") ? key : new File(key.getPath() + ".pub");
        return KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(unb64(read(pub))));
    }

    static String sign(File mod, File key) throws Exception {
        String mj = read(new File(mod, "mod.json"));
        String id = field(mj, "id"), version = field(mj, "version");
        if (id == null || version == null) throw new IllegalStateException("mod.json has no id or version");
        PrivateKey priv = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(unb64(read(key))));
        PublicKey pub = publicOf(key);
        String uuid = uuid(pub.getEncoded());
        StringBuilder m = new StringBuilder();
        m.append("{\"format\":1,\"id\":").append(q(id)).append(",\"version\":").append(q(version))
                .append(",\"uuid\":").append(q(uuid)).append(",\"key\":").append(q(b64(pub.getEncoded()))).append(",\"files\":{");
        List<String> files = list(mod);
        for (int i = 0; i < files.size(); i++) {
            if (i > 0) m.append(',');
            m.append(q(files.get(i))).append(':').append(q(sha256(new File(mod, files.get(i)))));
        }
        m.append("}}");
        byte[] bytes = m.toString().getBytes(StandardCharsets.UTF_8);
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(priv);
        s.update(bytes);
        File d = new File(mod, DIR);
        d.mkdirs();
        try (FileOutputStream o = new FileOutputStream(new File(d, "manifest.json"))) {
            o.write(bytes);
        }
        write(new File(d, "signature"), b64(s.sign()) + "\n");
        return "signed " + id + " " + version + ": " + files.size() + " files, mod uuid " + uuid;
    }

    /** null when the folder is signed and unchanged; otherwise why not. */
    static String verify(File mod, String expectUuid) throws Exception {
        File mf = new File(mod, DIR + "/manifest.json"), sf = new File(mod, DIR + "/signature");
        if (!mf.isFile() || !sf.isFile()) return "not signed";
        byte[] bytes = readBytes(mf);
        String man = new String(bytes, StandardCharsets.UTF_8);
        String key = field(man, "key"), uuid = field(man, "uuid");
        if (key == null || uuid == null) return "manifest has no key or uuid";
        byte[] k = unb64(key);
        if (!uuid(k).equals(uuid)) return "manifest uuid does not belong to its key";
        if (expectUuid != null && !expectUuid.equals(uuid)) return "signed by another key (uuid " + uuid + ")";
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initVerify(KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(k)));
        s.update(bytes);
        if (!s.verify(unb64(read(sf)))) return "signature does not match the manifest";
        int at = man.indexOf("\"files\":{");
        if (at < 0) return "manifest has no files";
        Matcher fm = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\":\"([0-9a-f]{64})\"").matcher(man.substring(at + 9));
        List<String> listed = new ArrayList<String>();
        while (fm.find()) {
            String p = unq(fm.group(1));
            listed.add(p);
            File f = new File(mod, p);
            if (!f.isFile()) return "missing file: " + p;
            if (!sha256(f).equals(fm.group(2))) return "file changed after signing: " + p;
        }
        for (String p : list(mod)) if (!listed.contains(p)) return "file not in the manifest: " + p;
        String mj = read(new File(mod, "mod.json"));
        if (!field(mj, "id").equals(field(man, "id")) || !field(mj, "version").equals(field(man, "version"))) {
            return "mod.json id or version differ from the manifest";
        }
        return null;
    }

    /** Every file under the mod but META-HMGAPI/ and .disabled, sorted. */
    static List<String> list(File mod) {
        List<String> out = new ArrayList<String>();
        walk(mod, "", out);
        Collections.sort(out);
        return out;
    }

    private static void walk(File d, String rel, List<String> out) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String p = rel.isEmpty() ? f.getName() : rel + "/" + f.getName();
            if (p.equals(DIR) || p.equals(".disabled")) continue;
            if (f.isDirectory()) walk(f, p, out);
            else out.add(p);
        }
    }

    /** A top-level string field of a JSON object (the first one of that name): enough for mod.json and the manifest. */
    static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
        return m.find() ? unq(m.group(1)) : null;
    }

    static String q(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    static String unq(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) {
                b.append(c);
                continue;
            }
            char e = s.charAt(++i);
            switch (e) {
                case 'n': b.append('\n'); break;
                case 't': b.append('\t'); break;
                case 'r': b.append('\r'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'u': b.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16)); i += 4; break;
                default: b.append(e);
            }
        }
        return b.toString();
    }

    static String sha256(File f) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) d.update(b, 0, n);
        }
        StringBuilder s = new StringBuilder(64);
        for (byte x : d.digest()) s.append(Character.forDigit(x >> 4 & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }

    static String b64(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }

    static byte[] unb64(String s) {
        return Base64.getDecoder().decode(s.replaceAll("[^A-Za-z0-9+/=]", ""));
    }

    static byte[] readBytes(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    static String read(File f) throws Exception {
        return new String(readBytes(f), StandardCharsets.UTF_8).trim();
    }

    static void write(File f, String s) throws Exception {
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(s.getBytes(StandardCharsets.UTF_8));
        }
    }
}
