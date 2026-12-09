package br.com.vertex.calendario;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Cofre: chave-mestra no Keystore protege a chave do cofre; arquivos em blocos AES-GCM de 64 KB. */
final class Vault {
    static final int CHUNK = 64 * 1024;
    static final int TAG = 16;
    static final int HEADER = 20;
    private static final String KS_ALIAS = "calendario_master";
    private static final SecureRandom RND = new SecureRandom();

    private static Vault inst;
    final Context ctx;
    final File dir;
    private SecretKeySpec vk;
    private final Map<String, String[]> index = new HashMap<>(); // id -> {mime, tipo}

    static synchronized Vault get(Context c) {
        if (inst == null) inst = new Vault(c.getApplicationContext());
        return inst;
    }

    private Vault(Context c) {
        ctx = c;
        dir = new File(c.getFilesDir(), "vault");
        dir.mkdirs();
        try {
            loadKey();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        reindex(readText("meta.enc"));
    }

    /* ---------- chave ---------- */
    private SecretKey master() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(KS_ALIAS)) {
            KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            g.init(new KeyGenParameterSpec.Builder(KS_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            g.generateKey();
        }
        return (SecretKey) ks.getKey(KS_ALIAS, null);
    }

    private void loadKey() throws Exception {
        File f = new File(dir, "vk.bin");
        if (f.exists()) {
            try {
                byte[] b = readAll(f);
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, master(), new GCMParameterSpec(128, b, 0, 12));
                vk = new SecretKeySpec(c.doFinal(b, 12, b.length - 12), "AES");
                return;
            } catch (Exception ignored) {
            }
        }
        byte[] k = new byte[32];
        RND.nextBytes(k);
        setKey(k);
        // novo id de cofre (usado para reconhecer backups de outra galeria)
        writeBytes(new File(dir, "vid.txt"), randomHex(8).getBytes("UTF-8"));
    }

    /** Define (e grava protegida pelo Keystore) a chave do cofre. */
    synchronized void setKey(byte[] k) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, master());
        byte[] iv = c.getIV(), ct = c.doFinal(k);
        byte[] out = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(ct, 0, out, iv.length, ct.length);
        writeBytes(new File(dir, "vk.bin"), out);
        vk = new SecretKeySpec(k, "AES");
    }

    byte[] keyBytes() {
        return vk.getEncoded();
    }

    String vaultId() {
        try {
            return new String(readAll(new File(dir, "vid.txt")), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    void setVaultId(String id) throws IOException {
        writeBytes(new File(dir, "vid.txt"), id.getBytes("UTF-8"));
    }

    /** Cifra com a chave do Keystore (não muda ao restaurar outro cofre). */
    byte[] encPref(byte[] plain) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, master());
        byte[] iv = c.getIV(), ct = c.doFinal(plain);
        byte[] out = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(ct, 0, out, iv.length, ct.length);
        return out;
    }

    byte[] decPref(byte[] b) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, master(), new GCMParameterSpec(128, b, 0, 12));
        return c.doFinal(b, 12, b.length - 12);
    }

    /* ---------- blobs pequenos (meta/app/miniaturas) ---------- */
    byte[] encBlob(byte[] plain) throws Exception {
        byte[] iv = new byte[12];
        RND.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, vk, new GCMParameterSpec(128, iv));
        byte[] ct = c.doFinal(plain);
        byte[] out = new byte[12 + ct.length];
        System.arraycopy(iv, 0, out, 0, 12);
        System.arraycopy(ct, 0, out, 12, ct.length);
        return out;
    }

    byte[] decBlob(byte[] b) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, vk, new GCMParameterSpec(128, b, 0, 12));
        return c.doFinal(b, 12, b.length - 12);
    }

    String readText(String name) {
        try {
            File f = new File(dir, name);
            if (!f.exists()) return null;
            return new String(decBlob(readAll(f)), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    void writeText(String name, String text) throws Exception {
        writeBytes(new File(dir, name), encBlob(text.getBytes("UTF-8")));
        if (name.equals("meta.enc")) reindex(text);
    }

    void reindex(String metaJson) {
        synchronized (index) {
            index.clear();
            if (metaJson == null) return;
            try {
                JSONArray a = new JSONObject(metaJson).optJSONArray("items");
                if (a == null) return;
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    index.put(o.getString("id"), new String[]{o.optString("mime", ""), o.optString("type", "image")});
                }
            } catch (Exception ignored) {
            }
        }
    }

    String mimeOf(String id) {
        synchronized (index) {
            String[] x = index.get(id);
            if (x == null) return null;
            if (x[0] != null && x[0].contains("/")) return x[0];
            return x[1].equals("video") ? "video/mp4" : x[1].equals("audio") ? "audio/mpeg" : "image/jpeg";
        }
    }

    /* ---------- arquivos em blocos ---------- */
    File bin(String id) {
        return new File(dir, id + ".bin");
    }

    File thumb(String id) {
        return new File(dir, id + ".th");
    }

    private static byte[] ivFor(byte[] base, int idx) {
        byte[] iv = new byte[12];
        System.arraycopy(base, 0, iv, 0, 8);
        ByteBuffer.wrap(iv, 8, 4).putInt(idx);
        return iv;
    }

    private Cipher chunkCipher(int mode, byte[] base, int idx) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, vk, new GCMParameterSpec(128, ivFor(base, idx)));
        return c;
    }

    interface Progress {
        boolean tick(long bytes); // false = cancelar
    }

    /** Criptografa o fluxo para o arquivo; devolve {tamanho, sha256hex}. */
    String[] encryptStream(InputStream in, File out, Progress p) throws Exception {
        byte[] base = new byte[8];
        RND.nextBytes(base);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        RandomAccessFile raf = new RandomAccessFile(out, "rw");
        try {
            raf.setLength(0);
            raf.write(new byte[HEADER]);
            byte[] buf = new byte[CHUNK];
            long total = 0;
            int idx = 0;
            while (true) {
                int n = fill(in, buf);
                if (n <= 0) break;
                md.update(buf, 0, n);
                raf.write(chunkCipher(Cipher.ENCRYPT_MODE, base, idx++).doFinal(buf, 0, n));
                total += n;
                if (p != null && !p.tick(total)) throw new Cancel();
                if (n < CHUNK) break;
            }
            ByteBuffer h = ByteBuffer.allocate(HEADER);
            h.put(new byte[]{'C', 'V', '1', 0}).put(base).putLong(total);
            raf.seek(0);
            raf.write(h.array());
            return new String[]{String.valueOf(total), hex(md.digest())};
        } finally {
            raf.close();
        }
    }

    static final class Cancel extends Exception {
    }

    private static int fill(InputStream in, byte[] b) throws IOException {
        int off = 0;
        while (off < b.length) {
            int n = in.read(b, off, b.length - off);
            if (n < 0) break;
            off += n;
        }
        return off;
    }

    long plainLength(File f) throws IOException {
        RandomAccessFile r = new RandomAccessFile(f, "r");
        try {
            byte[] h = new byte[HEADER];
            r.readFully(h);
            return ByteBuffer.wrap(h, 12, 8).getLong();
        } finally {
            r.close();
        }
    }

    /** Verifica lendo e decifrando tudo; devolve o SHA-256 do conteúdo. */
    String hashEncrypted(File f, Progress p) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream in = openRange(f, 0, plainLength(f) - 1);
        try {
            byte[] b = new byte[CHUNK];
            int n;
            long t = 0;
            while ((n = in.read(b)) > 0) {
                md.update(b, 0, n);
                t += n;
                if (p != null && !p.tick(t)) throw new Cancel();
            }
        } finally {
            in.close();
        }
        return hex(md.digest());
    }

    /** Fluxo decifrado dos bytes [start..end] (inclusive), com leitura adiantada em outra thread. */
    InputStream openRange(final File f, final long start, final long end) throws IOException {
        final RandomAccessFile r = new RandomAccessFile(f, "r");
        byte[] h = new byte[HEADER];
        r.readFully(h);
        final byte[] base = new byte[8];
        System.arraycopy(h, 4, base, 0, 8);
        final long plen = ByteBuffer.wrap(h, 12, 8).getLong();
        final long last = Math.min(end, plen - 1);
        final int lastIdx = last < 0 ? -1 : (int) (last / CHUNK);
        final java.nio.channels.FileChannel ch = r.getChannel();
        return new InputStream() {
            long pos = start;
            volatile byte[] cur = null;
            volatile int curIdx = -1;
            volatile Thread prod;
            volatile java.util.concurrent.ArrayBlockingQueue<Object[]> q;
            volatile boolean closed;

            private void startProd(final int from) {
                stopProd();
                final java.util.concurrent.ArrayBlockingQueue<Object[]> queue = new java.util.concurrent.ArrayBlockingQueue<>(10);
                q = queue;
                prod = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            for (int idx = from; idx <= lastIdx && !closed; idx++) {
                                long plainStart = (long) idx * CHUNK;
                                int plainLen = (int) Math.min(CHUNK, plen - plainStart);
                                ByteBuffer bb = ByteBuffer.allocate(plainLen + TAG);
                                long off = HEADER + (long) idx * (CHUNK + TAG);
                                while (bb.hasRemaining()) {
                                    int n = ch.read(bb, off + bb.position());
                                    if (n < 0) throw new IOException("fim inesperado");
                                }
                                byte[] pt = chunkCipher(Cipher.DECRYPT_MODE, base, idx).doFinal(bb.array());
                                queue.put(new Object[]{idx, pt});
                            }
                        } catch (InterruptedException e) {
                            // fechado ou reposicionado
                        } catch (Throwable e) {
                            try {
                                queue.put(new Object[]{-1, new IOException("bloco inválido")});
                            } catch (InterruptedException ignored) {
                            }
                        }
                    }
                }, "vault-readahead");
                prod.setDaemon(true);
                prod.start();
            }

            private void stopProd() {
                Thread t = prod;
                if (t != null) t.interrupt();
                prod = null;
                q = null;
            }

            private void load() throws IOException {
                int idx = (int) (pos / CHUNK);
                if (idx == curIdx && cur != null) return;
                if (closed) throw new IOException("fechado");
                if (prod == null || q == null) startProd(idx);
                try {
                    while (true) {
                        java.util.concurrent.ArrayBlockingQueue<Object[]> qq = q;
                        if (closed || qq == null) throw new IOException("fechado");
                        Object[] it = qq.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                        if (it == null) continue; // espera sem travar para sempre se o fluxo for fechado
                        if (it[1] instanceof IOException) throw (IOException) it[1];
                        int got = (Integer) it[0];
                        if (got < idx) continue; // avançou (skip): descarta
                        if (got > idx) { // voltou: reinicia a partir do bloco certo
                            startProd(idx);
                            continue;
                        }
                        cur = (byte[]) it[1];
                        curIdx = idx;
                        return;
                    }
                } catch (InterruptedException e) {
                    throw new IOException("interrompido");
                }
            }

            @Override
            public int read() throws IOException {
                byte[] b = new byte[1];
                int n = read(b, 0, 1);
                return n < 0 ? -1 : (b[0] & 0xff);
            }

            @Override
            public int read(byte[] b, int o, int len) throws IOException {
                try {
                    if (closed) throw new IOException("fechado");
                    if (len == 0) return 0;
                    if (pos > last) return -1;
                    load();
                    byte[] c = cur;
                    if (c == null || closed) throw new IOException("fechado");
                    int inChunk = (int) (pos - (long) curIdx * CHUNK);
                    int n = (int) Math.min(Math.min(len, c.length - inChunk), last - pos + 1);
                    if (n <= 0) return -1;
                    System.arraycopy(c, inChunk, b, o, n);
                    pos += n;
                    return n;
                } catch (IOException e) {
                    throw e;
                } catch (Throwable t) {
                    // nunca deixa estourar erro solto na thread do WebView (derrubava o app)
                    throw new IOException("leitura falhou");
                }
            }

            @Override
            public int available() {
                return (int) Math.min(Integer.MAX_VALUE, Math.max(0, last - pos + 1));
            }

            @Override
            public long skip(long n) {
                long k = Math.max(0, Math.min(n, last - pos + 1));
                pos += k;
                return k;
            }

            @Override
            public void close() throws IOException {
                closed = true;
                stopProd();
                try {
                    r.close();
                } catch (Throwable ignored) {
                }
            }
        };
    }

    void delete(String id) {
        bin(id).delete();
        thumb(id).delete();
        new File(dir, id + ".tmp").delete();
    }

    void wipeFiles() {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String n = f.getName();
            if (n.endsWith(".bin") || n.endsWith(".th") || n.endsWith(".tmp") || n.equals("meta.enc") || n.equals("app.enc")) f.delete();
        }
        reindex(null);
    }

    /* ---------- derivação (PIN e senha de backup) ---------- */
    static byte[] pbkdf2(char[] pass, byte[] salt, int iter, int bytes) throws Exception {
        SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        return f.generateSecret(new PBEKeySpec(pass, salt, iter, bytes * 8)).getEncoded();
    }

    static byte[] gcm(boolean enc, byte[] key, byte[] iv, byte[] data) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(enc ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        return c.doFinal(data);
    }

    static byte[] random(int n) {
        byte[] b = new byte[n];
        RND.nextBytes(b);
        return b;
    }

    static String randomHex(int bytes) {
        return hex(random(bytes));
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    static byte[] unhex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    /* ---------- arquivos ---------- */
    static byte[] readAll(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        } finally {
            in.close();
        }
    }

    static void writeBytes(File f, byte[] data) throws IOException {
        File t = new File(f.getPath() + ".w");
        FileOutputStream o = new FileOutputStream(t);
        try {
            o.write(data);
            o.getFD().sync();
        } finally {
            o.close();
        }
        if (!t.renameTo(f)) {
            f.delete();
            t.renameTo(f);
        }
    }
}
