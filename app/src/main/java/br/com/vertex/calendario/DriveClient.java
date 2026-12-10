package br.com.vertex.calendario;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;


import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Backup criptografado na pasta "Calendario Backup" do Google Drive (login pelo Vertex, escopo drive.file). */
final class DriveClient {
    static final String SCOPE_DRIVE = "https://www.googleapis.com/auth/drive.appdata";
    private static final String API = "https://www.googleapis.com/drive/v3/";
    private static final String UP = "https://www.googleapis.com/upload/drive/v3/";
    private static final int ITER = 200000;
    private static final int PART = 8 * 1024 * 1024;

    interface Sink {
        void emit(String name, JSONObject payload);
    }

    static final class DriveEx extends Exception {
        final String code;

        DriveEx(String code, String msg) {
            super(msg);
            this.code = code;
        }
    }

    private final Context ctx;
    private final Vault vault;
    private String token;
    volatile boolean cancel, paused;

    private final int slot;
    private DriveClient peer, parent;

    DriveClient(Context c) {
        this(c, 1);
    }

    DriveClient(Context c, int s) {
        ctx = c;
        vault = Vault.get(c);
        slot = s == 2 ? 2 : 1;
    }

    static String pn(int s) {
        return s == 2 ? "drive2" : "drive";
    }

    boolean connected(int s) {
        return ctx.getSharedPreferences(pn(s), Context.MODE_PRIVATE).getBoolean("on", false);
    }

    private DriveClient cl(int s) {
        if (s == slot) return this;
        if (peer == null) {
            peer = new DriveClient(ctx, s);
            peer.parent = this;
        }
        return peer;
    }

    /** Armazenamento real da conta: {limite, usado}. Limite 0 = ilimitado/desconhecido. */
    long[] quota() throws Exception {
        JSONObject o = new JSONObject(new String(json("GET", API + "about?fields=storageQuota", null, null), "UTF-8")).optJSONObject("storageQuota");
        return new long[]{o == null ? 0 : o.optLong("limit", 0), o == null ? 0 : o.optLong("usage", 0)};
    }

    private int pickSlot(long[] free, boolean two, long len) throws DriveEx {
        long need = len + 32L * 1024 * 1024;
        if (free[1] >= need) {
            free[1] -= len;
            return 1;
        }
        if (two && free[2] >= need) {
            free[2] -= len;
            return 2;
        }
        throw new DriveEx("QUOTA", two ? "Espaço insuficiente nas duas contas do Google Drive." : "Espaço insuficiente no Google Drive. Adicione uma conta secundária para continuar o backup.");
    }

    /** Lista da conta principal + arquivos .bin/.th da secundária; remove cópias duplicadas. */
    private Map<String, Remote> listAll() throws Exception {
        Map<String, Remote> m = listRemote();
        if (slot == 1 && connected(2)) {
            Map<String, Remote> m2;
            try {
                m2 = cl(2).listRemote();
            } catch (DriveEx e) {
                throw new DriveEx(e.code, "Conta secundária: " + e.getMessage());
            }
            for (Map.Entry<String, Remote> e : m2.entrySet()) {
                String n = e.getKey();
                if (!(n.endsWith(".bin") || n.endsWith(".th"))) continue;
                if (m.containsKey(n)) cl(2).deleteRemote(e.getValue().id);
                else m.put(n, e.getValue());
            }
        }
        return m;
    }

    private void deleteRemote(Remote r) {
        cl(r.slot).deleteRemote(r.id);
    }

    private boolean needsUpload(String id, long len, Remote r) {
        if (r == null) return true;
        if (r.size == len) return false;
        long k = ctx.getSharedPreferences("bkdone", Context.MODE_PRIVATE).getLong(id, -1);
        return k != -1 && k != len;
    }

    /* ---------- autorização (login pelo Vertex) ---------- */
    static final String VX = "https://vertex-supremo.vertextecbr.workers.dev/api/vertex/cal/drive/";
    static final String FOLDER = "Calendario Backup";
    private String folder;
    private boolean appData;

    /** POST JSON no Vertex. */
    static JSONObject vx(String path, JSONObject body) throws Exception {
        HttpURLConnection c;
        try {
            c = (HttpURLConnection) new URL(VX + path).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("User-Agent", "Calendario");
            byte[] b = body.toString().getBytes("UTF-8");
            c.setFixedLengthStreamingMode(b.length);
            c.getOutputStream().write(b);
            int code = c.getResponseCode();
            JSONObject o;
            try {
                o = new JSONObject(new String(readBody(c), "UTF-8"));
            } catch (Exception e) {
                o = new JSONObject();
            }
            o.put("_status", code);
            return o;
        } catch (UnknownHostException e) {
            throw new DriveEx("NO_NET", "Sem internet.");
        } catch (java.io.IOException e) {
            throw new DriveEx("NO_NET", "Sem conexão com o servidor de login.");
        }
    }

    static void saveRefresh(Context ctx, String rt, String email) throws Exception {
        saveRefresh(ctx, rt, email, 1);
    }

    static void saveRefresh(Context ctx, String rt, String email, int slot) throws Exception {
        ctx.getSharedPreferences(pn(slot), Context.MODE_PRIVATE).edit().putBoolean("on", true).putString("email", email)
                .putString("rt", Vault.hex(Vault.get(ctx).encPref(rt.getBytes("UTF-8")))).remove("folder").remove("appdata").apply();
    }

    static String refresh(Context ctx) {
        return refresh(ctx, 1);
    }

    static String refresh(Context ctx, int slot) {
        try {
            String h = ctx.getSharedPreferences(pn(slot), Context.MODE_PRIVATE).getString("rt", "");
            if (h.isEmpty()) return null;
            return new String(Vault.get(ctx).decPref(Vault.unhex(h)), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    private String token(boolean refresh) throws Exception {
        if (token != null && !refresh) return token;
        String rt = refresh(ctx, slot);
        if (rt == null) throw new DriveEx("AUTH", "Conecte a conta do Google Drive.");
        JSONObject o = vx("token", new JSONObject().put("rt", rt));
        if (o.optInt("_status") == 401) {
            ctx.getSharedPreferences(pn(slot), Context.MODE_PRIVATE).edit().putBoolean("on", false).apply();
            throw new DriveEx("AUTH", o.optString("error", "Acesso revogado. Conecte de novo."));
        }
        token = o.optString("access_token", "");
        if (token.isEmpty()) {
            token = null;
            throw new DriveEx("AUTH", o.optString("error", "Não foi possível autorizar a conta Google."));
        }
        return token;
    }

    /** Pasta do backup. Tenta a pasta comum (escopo drive.file); se o token só tiver acesso à área do app (drive.appdata), usa appDataFolder. */
    private String folder() throws Exception {
        if (folder != null) return folder;
        android.content.SharedPreferences d = ctx.getSharedPreferences(pn(slot), Context.MODE_PRIVATE);
        if (d.getBoolean("appdata", false)) {
            appData = true;
            folder = "appDataFolder";
            return folder;
        }
        try {
            String q = "name='" + FOLDER + "' and mimeType='application/vnd.google-apps.folder' and trashed=false";
            JSONObject o = new JSONObject(new String(json("GET", API + "files?pageSize=10&q=" + java.net.URLEncoder.encode(q, "UTF-8") + "&fields=" + java.net.URLEncoder.encode("files(id,modifiedTime)", "UTF-8") + "&orderBy=modifiedTime%20desc", null, null), "UTF-8"));
            JSONArray a = o.optJSONArray("files");
            if (a != null && a.length() > 0) folder = a.getJSONObject(0).getString("id");
            else {
                byte[] meta = new JSONObject().put("name", FOLDER).put("mimeType", "application/vnd.google-apps.folder").toString().getBytes("UTF-8");
                folder = new JSONObject(new String(json("POST", API + "files?fields=id", "application/json; charset=UTF-8", meta), "UTF-8")).getString("id");
            }
        } catch (DriveEx e) {
            if (!"PERM".equals(e.code)) throw e;
            appData = true;
            folder = "appDataFolder";
        }
        d.edit().putString("folder", folder).apply();
        return folder;
    }

    /* ---------- HTTP ---------- */
    private HttpURLConnection open(String method, String url, boolean refresh) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        c.setRequestProperty("Authorization", "Bearer " + token(refresh));
        c.setRequestProperty("User-Agent", "Calendario");
        return c;
    }

    private static byte[] readBody(HttpURLConnection c) {
        try {
            InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return new byte[0];
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            in.close();
            return o.toByteArray();
        } catch (Exception e) {
            return new byte[0];
        }
    }

    private DriveEx httpError(int code, byte[] body) {
        String s = new String(body);
        if (code == 401) return new DriveEx("AUTH", "Sessão expirada.");
        if (code == 403 && (s.contains("storageQuota") || s.contains("quota"))) return new DriveEx("QUOTA", "Sem espaço no Drive.");
        String why = "";
        try {
            JSONObject e = new JSONObject(s).optJSONObject("error");
            if (e != null) why = e.optString("message", "");
        } catch (Exception ignored) {
        }
        if (code == 403 || code == 404) return new DriveEx("PERM", "Erro " + code + " no Google Drive" + (why.isEmpty() ? "." : ": " + why));
        return new DriveEx("HTTP", "Erro " + code + " no Google Drive" + (why.isEmpty() ? "." : ": " + why));
    }

    /** Executa uma requisição simples com um retry de token. */
    private byte[] json(String method, String url, String contentType, byte[] body) throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                HttpURLConnection c = open(method, url, attempt > 0);
                if (body != null) {
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", contentType);
                    c.setFixedLengthStreamingMode(body.length);
                    OutputStream o = c.getOutputStream();
                    o.write(body);
                    o.close();
                }
                int code = c.getResponseCode();
                byte[] r = readBody(c);
                if (code == 401 && attempt == 0) continue;
                if (code >= 400) throw httpError(code, r);
                return r;
            } catch (UnknownHostException e) {
                throw new DriveEx("NO_NET", "Sem internet.");
            }
        }
        throw new DriveEx("AUTH", "Sessão expirada.");
    }

    static final class Remote {
        String id;
        long size;
        int slot = 1;
    }

    private Map<String, Remote> listRemote() throws Exception {
        Map<String, Remote> m = new HashMap<>();
        String page = null;
        do {
            String u = API + "files?q=" + java.net.URLEncoder.encode("'" + folder() + "' in parents and trashed=false", "UTF-8") + (appData ? "&spaces=appDataFolder" : "") + "&pageSize=1000&fields=" + java.net.URLEncoder.encode("nextPageToken,files(id,name,size)", "UTF-8") + (page != null ? "&pageToken=" + page : "");
            JSONObject o = new JSONObject(new String(json("GET", u, null, null), "UTF-8"));
            JSONArray a = o.optJSONArray("files");
            if (a != null) for (int i = 0; i < a.length(); i++) {
                JSONObject f = a.getJSONObject(i);
                Remote r = new Remote();
                r.id = f.getString("id");
                r.size = f.optLong("size", 0);
                r.slot = slot;
                String nm = f.getString("name");
                Remote old = m.get(nm);
                if (old == null) m.put(nm, r);
                else if (r.size > old.size) {
                    deleteRemote(old.id);
                    m.put(nm, r);
                } else deleteRemote(r.id);
            }
            page = o.optString("nextPageToken", null);
            if (page != null && page.isEmpty()) page = null;
        } while (page != null);
        learn(m);
        return m;
    }

    /** Guarda em qual conta do Drive cada mídia está (id -> e-mail). */
    private void learn(Map<String, Remote> m) {
        try {
            String em = ctx.getSharedPreferences(pn(slot), Context.MODE_PRIVATE).getString("email", "");
            if (em == null || em.isEmpty()) return;
            android.content.SharedPreferences.Editor ed = ctx.getSharedPreferences("bkacct", Context.MODE_PRIVATE).edit();
            for (String n : m.keySet()) if (n.endsWith(".bin")) ed.putString(n.substring(0, n.length() - 4), em);
            ed.apply();
        } catch (Throwable ignored) {
        }
    }

    static String whereIs(Context c, String id) {
        try {
            return c.getSharedPreferences("bkacct", Context.MODE_PRIVATE).getString(id, "");
        } catch (Throwable e) {
            return "";
        }
    }

    /** Lê a lista da conta só para descobrir quais mídias estão nela. */
    void scan() throws Exception {
        listRemote();
    }

    private void deleteRemote(String id) {
        try {
            json("DELETE", API + "files/" + id, null, null);
        } catch (Exception ignored) {
        }
    }

    private void putSmall(String name, byte[] data, Remote existing) throws Exception {
        if (existing != null) {
            json("PATCH", UP + "files/" + existing.id + "?uploadType=media", "application/octet-stream", data);
            return;
        }
        String b = "calendario" + Vault.randomHex(6);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        String meta = new JSONObject().put("name", name).put("parents", new JSONArray().put(folder())).toString();
        o.write(("--" + b + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" + meta + "\r\n--" + b + "\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes("UTF-8"));
        o.write(data);
        o.write(("\r\n--" + b + "--").getBytes("UTF-8"));
        json("POST", UP + "files?uploadType=multipart", "multipart/related; boundary=" + b, o.toByteArray());
    }

    private void check() throws Exception {
        DriveClient r = parent != null ? parent : this;
        while (r.paused && !r.cancel) Thread.sleep(300);
        if (r.cancel) throw new DriveEx("CANCELED", "cancelado");
    }

    private interface Bytes {
        void on(long n) throws Exception;
    }

    private void putBig(File f, String name, Remote existing, Bytes cb) throws Exception {
        long total = f.length();
        String url = existing != null ? UP + "files/" + existing.id + "?uploadType=resumable" : UP + "files?uploadType=resumable";
        String loc = null;
        for (int attempt = 0; attempt < 2 && loc == null; attempt++) {
            HttpURLConnection c = open(existing != null ? "PATCH" : "POST", url, attempt > 0);
            byte[] body = (existing != null ? new JSONObject() : new JSONObject().put("name", name).put("parents", new JSONArray().put(folder()))).toString().getBytes("UTF-8");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            c.setRequestProperty("X-Upload-Content-Length", String.valueOf(total));
            c.setFixedLengthStreamingMode(body.length);
            c.getOutputStream().write(body);
            int code = c.getResponseCode();
            byte[] r = readBody(c);
            if (code == 401 && attempt == 0) continue;
            if (code >= 400) throw httpError(code, r);
            loc = c.getHeaderField("Location");
        }
        if (loc == null) throw new DriveEx("HTTP", "Drive não aceitou o envio.");
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            long off = 0;
            int fails = 0;
            byte[] buf = new byte[(int) Math.min(PART, Math.max(1, total))];
            while (off < total) {
                check();
                int n = (int) Math.min(PART, total - off);
                raf.seek(off);
                raf.readFully(buf, 0, n);
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(loc).openConnection();
                    c.setRequestMethod("PUT");
                    c.setConnectTimeout(20000);
                    c.setReadTimeout(120000);
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Range", "bytes " + off + "-" + (off + n - 1) + "/" + total);
                    c.setFixedLengthStreamingMode(n);
                    OutputStream o = c.getOutputStream();
                    int w = 0;
                    while (w < n) {
                        int k = Math.min(65536, n - w);
                        o.write(buf, w, k);
                        w += k;
                        if (cb != null) cb.on(off + w);
                        check();
                    }
                    o.close();
                    int code = c.getResponseCode();
                    byte[] r = readBody(c);
                    if (code == 200 || code == 201) {
                        off = total;
                        break;
                    }
                    if (code == 308) {
                        off += n;
                        fails = 0;
                        continue;
                    }
                    if (code == 401) {
                        token(true);
                        // sessão de upload é por URL: segue
                    }
                    if (code >= 500 || code == 401) throw new java.io.IOException("http " + code);
                    throw httpError(code, r);
                } catch (DriveEx e) {
                    throw e;
                } catch (UnknownHostException e) {
                    throw new DriveEx("NO_NET", "Sem internet.");
                } catch (java.io.IOException e) {
                    if (++fails > 6) throw new DriveEx("NO_NET", "Conexão interrompida.");
                    Thread.sleep(1500L * fails);
                    off = queryOffset(loc, total);
                    if (off >= total) break;
                }
            }
        } finally {
            raf.close();
        }
    }

    private long queryOffset(String loc, long total) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(loc).openConnection();
            c.setRequestMethod("PUT");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(0);
            c.setRequestProperty("Content-Range", "bytes */" + total);
            c.setConnectTimeout(20000);
            int code = c.getResponseCode();
            if (code == 200 || code == 201) return total;
            String rg = c.getHeaderField("Range");
            if (rg != null && rg.contains("-")) return Long.parseLong(rg.substring(rg.indexOf('-') + 1)) + 1;
        } catch (Exception ignored) {
        }
        return 0;
    }

    private void download(String id, File dest, Bytes cb) throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                HttpURLConnection c = open("GET", API + "files/" + id + "?alt=media", attempt > 0);
                int code = c.getResponseCode();
                if (code == 401 && attempt == 0) continue;
                if (code >= 400) throw httpError(code, readBody(c));
                InputStream in = c.getInputStream();
                OutputStream o = new FileOutputStream(dest);
                try {
                    byte[] b = new byte[65536];
                    int n;
                    long t = 0;
                    while ((n = in.read(b)) > 0) {
                        o.write(b, 0, n);
                        t += n;
                        if (cb != null) cb.on(t);
                        check();
                    }
                } finally {
                    o.close();
                    in.close();
                }
                return;
            } catch (UnknownHostException e) {
                throw new DriveEx("NO_NET", "Sem internet.");
            }
        }
    }

    private boolean onWifi() {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm.getActiveNetworkInfo();
            if (ni == null || !ni.isConnected()) return false;
            return !cm.isActiveNetworkMetered();
        } catch (Exception e) {
            return false;
        }
    }

    private boolean online() {
        try {
            NetworkInfo ni = ((ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE)).getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Exception e) {
            return false;
        }
    }

    /* ---------- senha do backup ---------- */
    static void setPassword(Context c, String pass) throws Exception {
        Vault v = Vault.get(c);
        byte[] salt = Vault.random(16), iv = Vault.random(12);
        byte[] key = Vault.pbkdf2(pass.toCharArray(), salt, ITER, 32);
        byte[] ct = Vault.gcm(true, key, iv, v.keyBytes());
        byte[] w = new byte[12 + ct.length];
        System.arraycopy(iv, 0, w, 0, 12);
        System.arraycopy(ct, 0, w, 12, ct.length);
        JSONObject o = new JSONObject().put("salt", Vault.hex(salt)).put("iter", ITER).put("wrap", Vault.hex(w));
        Vault.writeBytes(new File(v.dir, "bkpass.json"), o.toString().getBytes("UTF-8"));
    }

    /* ---------- backup ---------- */
    JSONObject backup(boolean wifiOnly, boolean incPhotos, boolean incVideos, boolean replace, Sink sink) throws Exception {
        if (!online()) throw new DriveEx("NO_NET", "Sem internet.");
        if (wifiOnly && !onWifi()) throw new DriveEx("NO_WIFI", "Sem Wi-Fi.");
        File pf = new File(vault.dir, "bkpass.json");
        if (!pf.exists()) throw new DriveEx("NO_PASS", "Defina a senha do backup.");
        JSONObject pass = new JSONObject(new String(Vault.readAll(pf), "UTF-8"));
        Map<String, Remote> remote = listAll();
        Remote man = remote.get("manifest.json");
        if (man != null) {
            File t = new File(ctx.getCacheDir(), "man.tmp");
            download(man.id, t, null);
            String rv = "";
            try {
                rv = new JSONObject(new String(Vault.readAll(t), "UTF-8")).optString("vid", "");
            } catch (Exception ignored) {
            }
            t.delete();
            if (!rv.equals(vault.vaultId())) {
                if (!replace) throw new DriveEx("REMOTE_EXISTS", "Existe um backup de outra galeria.");
                for (Remote r : remote.values()) deleteRemote(r);
                remote = new HashMap<>();
                man = null;
            }
        }
        String metaJson = vault.readText("meta.enc");
        JSONArray items = metaJson == null ? new JSONArray() : new JSONObject(metaJson).optJSONArray("items");
        if (items == null) items = new JSONArray();
        final boolean two = connected(2);
        final long[] free = {0, Long.MAX_VALUE, Long.MAX_VALUE};
        try {
            long[] q = quota();
            if (q[0] > 0) free[1] = Math.max(0, q[0] - q[1]);
        } catch (DriveEx e) {
            if ("AUTH".equals(e.code) || "NO_NET".equals(e.code)) throw e;
        }
        if (two) {
            try {
                long[] q = cl(2).quota();
                if (q[0] > 0) free[2] = Math.max(0, q[0] - q[1]);
            } catch (DriveEx e) {
                free[2] = 0;
            }
        }
        List<String> ids = new ArrayList<>();
        Set<String> wanted = new HashSet<>();
        Set<String> allIds = new HashSet<>();
        long totalBytes = 0, photos = 0, videos = 0, included = 0;
        List<String> todo = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.getJSONObject(i);
            boolean vid = "video".equals(o.optString("type"));
            boolean aud = "audio".equals(o.optString("type"));
            String id = o.getString("id");
            allIds.add(id);
            if (vid && !incVideos) continue;
            if (!vid && !aud && !incPhotos) continue;
            File b = vault.bin(id);
            if (!b.exists()) {
                // já está no Drive e foi liberado do aparelho: mantém no Drive
                Remote rb = remote.get(id + ".bin");
                if (rb != null) {
                    ids.add(id);
                    wanted.add(id + ".bin");
                    wanted.add(id + ".th");
                    included += rb.size;
                    if (vid) videos++; else if (!aud) photos++;
                }
                continue;
            }
            ids.add(id);
            wanted.add(id + ".bin");
            if (vault.thumb(id).exists()) wanted.add(id + ".th");
            included += b.length();
            if (vid) videos++; else if (!aud) photos++;
            Remote r = remote.get(id + ".bin");
            if (needsUpload(id, b.length(), r)) {
                todo.add(id);
                totalBytes += b.length();
            } else bkMark(id, b.length());
        }
        // remove do Drive o que não está mais no cofre
        for (Map.Entry<String, Remote> e : remote.entrySet()) {
            String n = e.getKey();
            if (!(n.endsWith(".bin") || n.endsWith(".th")) || wanted.contains(n)) continue;
            String base = n.substring(0, n.lastIndexOf('.'));
            // só apaga do Drive o que não existe mais na galeria (nunca por filtro de tipo)
            if (!allIds.contains(base)) deleteRemote(e.getValue());
        }
        long sent = 0;
        int done = 0;
        for (final String id : todo) {
            check();
            final File b = vault.bin(id);
            final long base = sent;
            final int d = done;
            final long tb = totalBytes;
            final int cnt = todo.size();
            final Remote exB = remote.get(id + ".bin");
            final int tslot = exB != null ? exB.slot : pickSlot(free, two, b.length());
            cl(tslot).putBig(b, id + ".bin", exB, new Bytes() {
                long lastEmit = 0;

                @Override
                public void on(long n) {
                    if (n - lastEmit > 256 * 1024 || n == b.length()) {
                        lastEmit = n;
                        emit(sink, "bk", d, cnt, base + n, tb, id);
                    }
                }
            });
            bkMark(id, b.length());
            File th = vault.thumb(id);
            if (th.exists() && (remote.get(id + ".th") == null || remote.get(id + ".th").size != th.length()))
                cl(remote.get(id + ".th") != null ? remote.get(id + ".th").slot : tslot).putSmall(id + ".th", Vault.readAll(th), remote.get(id + ".th"));
            sent += b.length();
            done++;
            emit(sink, "bk", done, todo.size(), sent, totalBytes, id);
        }
        // thumbs de itens já enviados que ainda não têm miniatura no Drive
        for (String id : ids) {
            File th = vault.thumb(id);
            if (th.exists() && remote.get(id + ".th") == null && !todo.contains(id)) cl(remote.get(id + ".bin") != null ? remote.get(id + ".bin").slot : 1).putSmall(id + ".th", Vault.readAll(th), null);
            check();
        }
        File me = new File(vault.dir, "meta.enc"), ap = new File(vault.dir, "app.enc");
        if (me.exists()) putSmall("meta.enc", Vault.readAll(me), remote.get("meta.enc"));
        if (ap.exists()) putSmall("app.enc", Vault.readAll(ap), remote.get("app.enc"));
        int albums = 0;
        try {
            albums = new JSONObject(metaJson).optJSONArray("albums").length();
        } catch (Exception ignored) {
        }
        JSONObject m = new JSONObject().put("v", 1).put("vid", vault.vaultId()).put("salt", pass.getString("salt")).put("iter", pass.getInt("iter")).put("wrap", pass.getString("wrap"))
                .put("date", System.currentTimeMillis()).put("photos", photos).put("videos", videos).put("items", ids.size()).put("bytes", included).put("albums", albums);
        putSmall("manifest.json", m.toString().getBytes("UTF-8"), remote.get("manifest.json"));
        try {
            listRemote();
            if (connected(2)) cl(2).listRemote();
        } catch (Throwable ignored) {
        }
        return new JSONObject().put("files", ids.size()).put("bytes", included);
    }

    /* registro local do que já foi enviado (evita reenviar tudo depois de liberar espaço) */
    private boolean bkDone(String id, long len) {
        try {
            return ctx.getSharedPreferences("bkdone", Context.MODE_PRIVATE).getLong(id, -1) == len;
        } catch (Throwable e) {
            return false;
        }
    }

    private void bkMark(String id, long len) {
        try {
            ctx.getSharedPreferences("bkdone", Context.MODE_PRIVATE).edit().putLong(id, len).apply();
        } catch (Throwable ignored) {
        }
    }

    /* ---------- liberar espaço do celular (só depois de conferir que está no Drive) ---------- */
    JSONObject offload() throws Exception {
        if (!online()) throw new DriveEx("NO_NET", "Sem internet.");
        Map<String, Remote> remote = listAll();
        Remote man = remote.get("manifest.json");
        if (man == null || remote.get("meta.enc") == null) throw new DriveEx("NOT_FOUND", "Faça o backup antes de liberar espaço.");
        File t = new File(ctx.getCacheDir(), "man.tmp");
        download(man.id, t, null);
        String rv = "";
        try {
            rv = new JSONObject(new String(Vault.readAll(t), "UTF-8")).optString("vid", "");
        } catch (Exception ignored) {
        }
        t.delete();
        if (!rv.equals(vault.vaultId())) throw new DriveEx("REMOTE_EXISTS", "O backup do Drive é de outra galeria.");
        String metaJson = vault.readText("meta.enc");
        JSONArray items = metaJson == null ? new JSONArray() : new JSONObject(metaJson).optJSONArray("items");
        long freed = 0;
        int count = 0, kept = 0;
        if (items != null) for (int i = 0; i < items.length(); i++) {
            String id = items.getJSONObject(i).getString("id");
            File b = vault.bin(id);
            if (!b.exists()) continue;
            Remote r = remote.get(id + ".bin");
            if (needsUpload(id, b.length(), r)) {
                kept++;
                continue;
            }
            // miniatura precisa estar no Drive também (a local fica no aparelho para a grade abrir rápido)
            long len = b.length();
            if (b.delete()) {
                freed += len;
                count++;
            }
        }
        return new JSONObject().put("freed", freed).put("count", count).put("kept", kept);
    }

    /* ---------- baixar do Drive sob demanda (ver foto/vídeo/áudio que saiu do aparelho) ---------- */
    private static final java.util.concurrent.ConcurrentHashMap<String, Object> LOCKS = new java.util.concurrent.ConcurrentHashMap<>();

    static File ensureLocal(Context c, String id, Sink sink) throws Exception {
        Vault v = Vault.get(c);
        File b = v.bin(id);
        if (b.exists()) return b;
        Object lock = new Object();
        Object old = LOCKS.putIfAbsent(id, lock);
        if (old != null) lock = old;
        synchronized (lock) {
            if (!b.exists()) {
                try {
                    new DriveClient(c).fetchOne(id, sink);
                } catch (DriveEx e) {
                    if (!"NOT_FOUND".equals(e.code)) throw e;
                    DriveClient p = new DriveClient(c);
                    try {
                        if (p.connected(2)) new DriveClient(c, 2).fetchOne(id, sink);
                        else throw e;
                    } catch (DriveEx e2) {
                        if (!"NOT_FOUND".equals(e2.code)) throw e2;
                        String w = whereIs(c, id);
                        String c1 = c.getSharedPreferences(pn(1), Context.MODE_PRIVATE).getString("email", "");
                        String c2 = p.connected(2) ? c.getSharedPreferences(pn(2), Context.MODE_PRIVATE).getString("email", "") : "";
                        boolean here = !w.isEmpty() && (w.equalsIgnoreCase(c1) || w.equalsIgnoreCase(c2));
                        throw new DriveEx("NOT_FOUND", w.isEmpty()
                                ? "Arquivo não encontrado nas contas conectadas. Conecte a conta onde ele foi salvo."
                                : here ? "Este arquivo estava na conta " + w + ", mas não está mais nela."
                                : "Este arquivo está salvo na conta " + w + ". Conecte essa conta para abrir.");
                    }
                }
            }
        }
        return b;
    }

    private void fetchOne(String id, Sink sink) throws Exception {
        if (!online()) throw new DriveEx("NO_NET", "Sem internet para baixar do Drive.");
        String q = "'" + folder() + "' in parents and trashed=false and (name='" + id + ".bin' or name='" + id + ".th')";
        String u = API + "files?q=" + java.net.URLEncoder.encode(q, "UTF-8") + (appData ? "&spaces=appDataFolder" : "") + "&pageSize=10&fields=" + java.net.URLEncoder.encode("files(id,name,size)", "UTF-8");
        JSONArray a = new JSONObject(new String(json("GET", u, null, null), "UTF-8")).optJSONArray("files");
        Remote rb = null, rt = null;
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject f = a.getJSONObject(i);
            Remote r = new Remote();
            r.id = f.getString("id");
            r.size = f.optLong("size", 0);
            if (f.getString("name").endsWith(".bin")) rb = r; else rt = r;
        }
        if (rb == null) throw new DriveEx("NOT_FOUND", "Arquivo não encontrado no Drive.");
        final Remote total = rb;
        final Sink sk = sink;
        File tmp = new File(vault.dir, id + ".tmp");
        try {
            download(rb.id, tmp, new Bytes() {
                long last = 0;

                @Override
                public void on(long n) {
                    if (sk != null && (n - last > 256 * 1024 || n == total.size)) {
                        last = n;
                        try {
                            sk.emit("prog", new JSONObject().put("kind", "dl").put("bytes", n).put("totalBytes", total.size));
                        } catch (Exception ignored) {
                        }
                    }
                }
            });
        } catch (Exception e) {
            tmp.delete();
            throw e;
        }
        if (tmp.length() != rb.size || !tmp.renameTo(vault.bin(id))) {
            tmp.delete();
            throw new DriveEx("HTTP", "O download do Drive não confere. Tente de novo.");
        }
        File lt = vault.thumb(id);
        if (rt != null && !lt.exists()) {
            try {
                download(rt.id, lt, null);
            } catch (Exception ignored) {
            }
        }
    }

    private static void emit(Sink s, String kind, int done, int total, long bytes, long totalBytes, String file) {
        try {
            s.emit("prog", new JSONObject().put("kind", kind).put("done", done).put("total", total).put("bytes", bytes).put("totalBytes", totalBytes).put("file", "arquivo " + (done + 1)));
        } catch (Exception ignored) {
        }
    }

    /* ---------- restauração ---------- */
    JSONObject list() throws Exception {
        if (!online()) throw new DriveEx("NO_NET", "Sem internet.");
        Map<String, Remote> remote = listRemote();
        Remote man = remote.get("manifest.json");
        JSONObject r = new JSONObject();
        if (man == null) return r.put("found", false);
        File t = new File(ctx.getCacheDir(), "man.tmp");
        download(man.id, t, null);
        JSONObject m = new JSONObject(new String(Vault.readAll(t), "UTF-8"));
        t.delete();
        return r.put("found", true).put("date", m.optLong("date")).put("bytes", m.optLong("bytes")).put("photos", m.optInt("photos")).put("videos", m.optInt("videos"));
    }

    JSONObject restore(String password, Sink sink) throws Exception {
        if (!online()) throw new DriveEx("NO_NET", "Sem internet.");
        Map<String, Remote> remote = listAll();
        Remote man = remote.get("manifest.json");
        if (man == null) throw new DriveEx("NOT_FOUND", "Nenhum backup encontrado.");
        File t = new File(ctx.getCacheDir(), "man.tmp");
        download(man.id, t, null);
        JSONObject m = new JSONObject(new String(Vault.readAll(t), "UTF-8"));
        t.delete();
        byte[] salt = Vault.unhex(m.getString("salt")), w = Vault.unhex(m.getString("wrap"));
        byte[] vkOld;
        try {
            byte[] key = Vault.pbkdf2(password.toCharArray(), salt, m.getInt("iter"), 32);
            byte[] iv = Arrays.copyOfRange(w, 0, 12), ct = Arrays.copyOfRange(w, 12, w.length);
            vkOld = Vault.gcm(false, key, iv, ct);
        } catch (Exception e) {
            throw new DriveEx("BAD_PASS", "Senha incorreta.");
        }
        boolean sameVault = m.optString("vid").equals(vault.vaultId());
        if (!sameVault) {
            vault.wipeFiles();
            vault.setKey(vkOld);
            vault.setVaultId(m.optString("vid"));
        }
        JSONObject pj = new JSONObject().put("salt", m.getString("salt")).put("iter", m.getInt("iter")).put("wrap", m.getString("wrap"));
        Vault.writeBytes(new File(vault.dir, "bkpass.json"), pj.toString().getBytes("UTF-8"));
        Remote rm = remote.get("meta.enc"), ra = remote.get("app.enc");
        if (rm == null) throw new DriveEx("NOT_FOUND", "Backup incompleto.");
        File tm = new File(vault.dir, "meta.enc.dl");
        download(rm.id, tm, null);
        String metaJson = new String(vault.decBlob(Vault.readAll(tm)), "UTF-8");
        tm.delete();
        if (ra != null) {
            File ta = new File(vault.dir, "app.enc.dl");
            download(ra.id, ta, null);
            vault.decBlob(Vault.readAll(ta));
            Vault.writeBytes(new File(vault.dir, "app.enc"), Vault.readAll(ta));
            ta.delete();
        }
        JSONObject meta = new JSONObject(metaJson);
        JSONArray items = meta.optJSONArray("items");
        if (items == null) items = new JSONArray();
        JSONArray keep = new JSONArray();
        int total = items.length(), done = 0, skipped = 0, photos = 0, videos = 0;
        long bytes = 0;
        for (int i = 0; i < items.length(); i++) {
            check();
            JSONObject o = items.getJSONObject(i);
            String id = o.getString("id");
            Remote rb = remote.get(id + ".bin"), rt = remote.get(id + ".th");
            File lb = vault.bin(id);
            if (lb.exists() && rb != null && lb.length() == rb.size) {
                skipped++;
            } else if (rb != null) {
                File tmp = new File(vault.dir, id + ".tmp");
                cl(rb.slot).download(rb.id, tmp, null);
                if (tmp.length() != rb.size || !tmp.renameTo(lb)) {
                    tmp.delete();
                    continue;
                }
            } else continue;
            File lt = vault.thumb(id);
            if (rt != null && (!lt.exists() || lt.length() != rt.size)) {
                try {
                    cl(rt.slot).download(rt.id, lt, null);
                } catch (DriveEx e) {
                    if (!"HTTP".equals(e.code)) throw e;
                }
            }
            keep.put(o);
            bytes += lb.length();
            if ("video".equals(o.optString("type"))) videos++; else if (!"audio".equals(o.optString("type"))) photos++;
            done++;
            try {
                sink.emit("prog", new JSONObject().put("kind", "rs").put("phase", "files").put("done", done).put("total", total));
            } catch (Exception ignored) {
            }
        }
        meta.put("items", keep);
        vault.writeText("meta.enc", meta.toString());
        JSONArray al = meta.optJSONArray("albums");
        return new JSONObject().put("items", keep.length()).put("bytes", bytes).put("albums", al == null ? 0 : al.length()).put("photos", photos).put("videos", videos).put("skipped", skipped);
    }
}
