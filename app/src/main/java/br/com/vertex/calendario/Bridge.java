package br.com.vertex.calendario;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;

import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInOptions;
import com.google.android.gms.tasks.Tasks;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Ponte entre a tela (JavaScript) e o Android. */
final class Bridge {
    private static final int REQ_PICK = 101, REQ_AUTH = 102, REQ_ALLFILES = 103, REQ_NOTIF = 104, REQ_MEDIA = 105;
    private final HostActivity a;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final Map<Integer, Integer> pending = new HashMap<>();
    private Importer importer;
    private volatile DriveClient drive;

    Bridge(HostActivity a) {
        this.a = a;
        deleteTree(new File(a.getCacheDir(), "share"));
    }

    private SharedPreferences sp(String n) {
        return a.getSharedPreferences(n, Context.MODE_PRIVATE);
    }

    void call(final String m, final String args, final int id) {
        pool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject in = new JSONObject(args == null || args.isEmpty() ? "{}" : args);
                    boolean longo = m.equals("vault.import") || m.equals("vault.export") || m.equals("drive.backup") || m.equals("drive.restore") || m.equals("drive.offload") || m.equals("drive.fetch");
                    Object r;
                    if (longo) Atualizador.OCUPADO.incrementAndGet();
                    try {
                        r = dispatch(m, in, id);
                    } finally {
                        if (longo) Atualizador.OCUPADO.decrementAndGet();
                    }
                    if (r != NOREPLY) a.reply(id, true, r == null ? "null" : (r instanceof String ? JSONObject.quote((String) r) : r.toString()));
                } catch (Throwable e) {
                    fail(id, e);
                }
            }
        });
    }

    private static final Object NOREPLY = new Object();

    private void fail(int id, Throwable e) {
        String code = "ERR";
        if (e instanceof Importer.CodeEx) code = ((Importer.CodeEx) e).code;
        else if (e instanceof DriveClient.DriveEx) code = ((DriveClient.DriveEx) e).code;
        try {
            a.reply(id, false, new JSONObject().put("error", e.getMessage() == null ? e.toString() : e.getMessage()).put("code", code).toString());
        } catch (Exception ignored) {
        }
    }

    private DriveClient.Sink sink() {
        return new DriveClient.Sink() {
            @Override
            public void emit(String name, JSONObject p) {
                a.ev(name, p.toString());
            }
        };
    }

    private Object dispatch(String m, final JSONObject in, final int id) throws Exception {
        final Vault v = Vault.get(a);
        switch (m) {
            case "state.load": {
                JSONObject o = new JSONObject();
                o.put("app", v.readText("app.enc") == null ? JSONObject.NULL : v.readText("app.enc"));
                o.put("meta", v.readText("meta.enc") == null ? JSONObject.NULL : v.readText("meta.enc"));
                o.put("hasPin", new File(v.dir, "pin.json").exists());
                return o;
            }
            case "state.saveApp":
                v.writeText("app.enc", in.getString("json"));
                return JSONObject.NULL;
            case "state.saveMeta":
                v.writeText("meta.enc", in.getString("json"));
                return JSONObject.NULL;
            case "app.info": {
                android.content.pm.PackageInfo pi = a.getPackageManager().getPackageInfo(a.getPackageName(), 0);
                return new JSONObject().put("versionName", pi.versionName);
            }
            case "app.secure":
                final boolean sec = in.optBoolean("on", true);
                a.runOnUiThread(new Runnable() {
                    public void run() {
                        a.setSecure(sec);
                    }
                });
                return JSONObject.NULL;
            case "app.landscape":
                final boolean on = in.optBoolean("on");
                a.runOnUiThread(new Runnable() {
                    public void run() {
                        a.setLandscape(on);
                    }
                });
                return JSONObject.NULL;
            case "app.keep":
                if (in.optBoolean("on")) ImportService.on(a); else ImportService.off(a);
                return JSONObject.NULL;
            case "app.finish":
                a.runOnUiThread(new Runnable() {
                    public void run() {
                        a.finish();
                    }
                });
                return JSONObject.NULL;
            case "app.moveToBack":
                a.runOnUiThread(new Runnable() {
                    public void run() {
                        a.moveTaskToBack(true);
                    }
                });
                return JSONObject.NULL;
            case "storage.info": {
                StatFs s = new StatFs(a.getFilesDir().getPath());
                return new JSONObject().put("free", s.getAvailableBytes()).put("total", s.getTotalBytes());
            }
            case "cache.clear":
                deleteTree(new File(a.getCacheDir(), "update"));
                return JSONObject.NULL;
            case "rem.set":
                Reminders.set(a, in.optJSONArray("alarms") == null ? new JSONArray() : in.getJSONArray("alarms"), in.optBoolean("sound", true), in.optBoolean("vibrate", false));
                return JSONObject.NULL;
            case "icon.update":
                if (in.has("dyn")) Icons.setDynamic(a, in.getBoolean("dyn")); else Icons.update(a);
                return JSONObject.NULL;
            case "update.check": {
                String msg = Atualizador.verificar(a, in.optBoolean("manual"));
                return new JSONObject().put("msg", msg);
            }

            /* ----- PIN e biometria ----- */
            case "pin.set": {
                byte[] salt = Vault.random(16);
                byte[] h = Vault.pbkdf2(in.getString("pin").toCharArray(), salt, 120000, 32);
                Vault.writeBytes(new File(v.dir, "pin.json"), new JSONObject().put("salt", Vault.hex(salt)).put("hash", Vault.hex(h)).toString().getBytes("UTF-8"));
                return JSONObject.NULL;
            }
            case "pin.verify": {
                File f = new File(v.dir, "pin.json");
                if (!f.exists()) return new JSONObject().put("ok", false);
                JSONObject o = new JSONObject(new String(Vault.readAll(f), "UTF-8"));
                byte[] h = Vault.pbkdf2(in.getString("pin").toCharArray(), Vault.unhex(o.getString("salt")), 120000, 32);
                return new JSONObject().put("ok", java.security.MessageDigest.isEqual(h, Vault.unhex(o.getString("hash"))));
            }
            case "bio.prompt":
                bio(id);
                return NOREPLY;

            /* ----- permissões ----- */
            case "perm.status": {
                boolean all = Build.VERSION.SDK_INT >= 30 ? Environment.isExternalStorageManager() : granted(Manifest.permission.WRITE_EXTERNAL_STORAGE);
                boolean media = Build.VERSION.SDK_INT >= 33 ? granted("android.permission.READ_MEDIA_IMAGES") : granted(Manifest.permission.READ_EXTERNAL_STORAGE);
                boolean share = a.getPackageManager().getComponentEnabledSetting(new ComponentName(a, ShareActivity.class)) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
                return new JSONObject().put("allFiles", all).put("media", media).put("share", share);
            }
            case "perm.requestAll":
                a.external = true;
                a.runOnUiThread(new Runnable() {
                    public void run() {
                        requestAll();
                    }
                });
                return JSONObject.NULL;
            case "perm.openSettings":
                a.external = true;
                a.startActivityForResult(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.getPackageName())), REQ_ALLFILES);
                return JSONObject.NULL;
            case "perm.notif":
                if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
                    pending.put(REQ_NOTIF, id);
                    a.external = true;
                    a.runOnUiThread(new Runnable() {
                        public void run() {
                            a.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
                        }
                    });
                    return NOREPLY;
                }
                return JSONObject.NULL;
            case "share.setEnabled":
                a.getPackageManager().setComponentEnabledSetting(new ComponentName(a, ShareActivity.class),
                        in.optBoolean("on", true) ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
                return JSONObject.NULL;
            case "share.info":
                return shareInfo();

            /* ----- importação e cofre ----- */
            case "pick.media": {
                pending.put(REQ_PICK, id);
                a.external = true;
                a.runOnUiThread(new Runnable() {
                    public void run() {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*", "audio/*", "application/ogg"}).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                        a.startActivityForResult(i, REQ_PICK);
                    }
                });
                return NOREPLY;
            }
            case "vault.import": {
                importer = new Importer(a);
                return importer.run(Uri.parse(in.getString("uri")), in.optString("name", "arquivo"), in.optLong("size", 0), in.optString("mime", ""), in.optBoolean("del"), new Importer.Events() {
                    public void prog(String phase, long bytes) {
                        try {
                            a.ev("prog", new JSONObject().put("kind", "imp").put("phase", phase).put("bytes", bytes).toString());
                        } catch (Exception ignored) {
                        }
                    }
                });
            }
            case "vault.cancel":
                if (importer != null) importer.cancel = true;
                return JSONObject.NULL;
            case "vault.export":
                return Exportador.salvar(a, in.getString("id").replaceAll("[^0-9a-f]", ""), in.optString("name", "arquivo"));
            case "vault.share": {
                JSONArray ids = in.getJSONArray("ids"), names = in.optJSONArray("names");
                File dir = new File(a.getCacheDir(), "share");
                deleteTree(dir);
                if (!dir.mkdirs() && !dir.isDirectory()) throw new Exception("sem espaço para preparar");
                final ArrayList<Uri> uris = new ArrayList<Uri>();
                String tipo = null;
                boolean misto = false;
                for (int i = 0; i < ids.length(); i++) {
                    String vid = ids.getString(i).replaceAll("[^0-9a-f]", "");
                    File f = Exportador.copiaTemp(a, vid, names != null ? names.optString(i, "arquivo") : "arquivo", dir);
                    String mt = Vault.get(a).mimeOf(vid);
                    if (tipo == null) tipo = mt;
                    else if (!tipo.equals(mt)) misto = true;
                    uris.add(FileProvider.getUriForFile(a, a.getPackageName() + ".fp", f));
                }
                if (uris.isEmpty()) throw new Exception("nada para compartilhar");
                final String mimeFinal = (misto || tipo == null) ? "*/*" : tipo;
                a.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Intent it = new Intent(uris.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE);
                        it.setType(mimeFinal);
                        if (uris.size() == 1) it.putExtra(Intent.EXTRA_STREAM, uris.get(0));
                        else it.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                        ClipData cd = ClipData.newRawUri("", uris.get(0));
                        for (int i = 1; i < uris.size(); i++) cd.addItem(new ClipData.Item(uris.get(i)));
                        it.setClipData(cd);
                        it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        a.startActivity(Intent.createChooser(it, "Compartilhar"));
                    }
                });
                return new JSONObject().put("count", uris.size());
            }
            case "vault.delete":
                v.delete(in.getString("id").replaceAll("[^0-9a-f]", ""));
                return JSONObject.NULL;

            /* ----- Google Drive ----- */
            case "drive.status": {
                SharedPreferences d = sp(DriveClient.pn(in.optInt("slot", 1)));
                return new JSONObject().put("connected", d.getBoolean("on", false)).put("email", d.getString("email", ""));
            }
            case "drive.quota": {
                JSONArray arr = new JSONArray();
                for (int s = 1; s <= 2; s++) {
                    SharedPreferences d = sp(DriveClient.pn(s));
                    if (!d.getBoolean("on", false)) continue;
                    JSONObject o = new JSONObject().put("slot", s).put("email", d.getString("email", ""));
                    try {
                        long[] q = new DriveClient(a, s).quota();
                        o.put("limit", q[0]).put("usage", q[1]);
                    } catch (Throwable t) {
                        o.put("error", true);
                    }
                    arr.put(o);
                }
                return new JSONObject().put("accounts", arr);
            }
            case "drive.signIn":
                signIn(id, in.optInt("slot", 1));
                return NOREPLY;
            case "drive.signOut": {
                final int sl = in.optInt("slot", 1);
                if (sl == 1 && sp(DriveClient.pn(2)).getBoolean("on", false))
                    throw new DriveClient.DriveEx("PRIMARY_NEEDED", "A conta principal precisa continuar conectada para abrir as mídias. Remova a secundária antes.");
                final String rt = DriveClient.refresh(a, sl);
                sp(DriveClient.pn(sl)).edit().clear().apply();
                if (rt != null) try {
                    DriveClient.vx("revoke", new JSONObject().put("rt", rt));
                } catch (Throwable ignored) {
                }
                return JSONObject.NULL;
            }
            case "backup.setPassword":
                DriveClient.setPassword(a, in.getString("password"));
                return JSONObject.NULL;
            case "drive.backup": {
                drive = new DriveClient(a);
                ImportService.on(a);
                try {
                    return drive.backup(in.optBoolean("wifiOnly", true), in.optBoolean("incPhotos", true), in.optBoolean("incVideos", true), in.optBoolean("replace"), sink());
                } finally {
                    ImportService.off(a);
                    drive = null;
                }
            }
            case "drive.offload": {
                drive = new DriveClient(a);
                ImportService.on(a);
                try {
                    return drive.offload();
                } finally {
                    ImportService.off(a);
                    drive = null;
                }
            }
            case "drive.where":
                return new JSONObject().put("email", DriveClient.whereIs(a, in.optString("id", "").replaceAll("[^0-9a-f]", "")));
            case "drive.scan": {
                for (int s2 = 1; s2 <= 2; s2++) {
                    if (!sp(DriveClient.pn(s2)).getBoolean("on", false)) continue;
                    try {
                        new DriveClient(a, s2).scan();
                    } catch (Throwable ignored) {
                    }
                }
                return new JSONObject().put("ok", true);
            }
            case "drive.fetch": {
                ImportService.on(a);
                try {
                    DriveClient.ensureLocal(a, in.getString("id").replaceAll("[^0-9a-f]", ""), sink());
                } finally {
                    ImportService.off(a);
                }
                return new JSONObject().put("ok", true);
            }
            case "vault.have": {
                JSONArray have = new JSONArray();
                File[] fs = v.dir.listFiles();
                if (fs != null) for (File f : fs) {
                    String n = f.getName();
                    if (n.endsWith(".bin")) have.put(n.substring(0, n.length() - 4));
                }
                return new JSONObject().put("ids", have);
            }
            case "drive.list":
                return new DriveClient(a).list();
            case "drive.restore": {
                drive = new DriveClient(a);
                ImportService.on(a);
                try {
                    return drive.restore(in.getString("password"), sink());
                } finally {
                    ImportService.off(a);
                    drive = null;
                }
            }
            case "drive.pause":
                if (drive != null) drive.paused = in.optBoolean("on");
                return JSONObject.NULL;
            case "drive.cancel":
                if (drive != null) drive.cancel = true;
                return JSONObject.NULL;
            default:
                throw new Exception("método desconhecido: " + m);
        }
    }

    private boolean granted(String p) {
        return ContextCompat.checkSelfPermission(a, p) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestAll() {
        ArrayList<String> ps = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) {
            ps.add("android.permission.READ_MEDIA_IMAGES");
            ps.add("android.permission.READ_MEDIA_VIDEO");
        } else {
            ps.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            if (Build.VERSION.SDK_INT <= 29) ps.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
        ArrayList<String> need = new ArrayList<>();
        for (String p : ps) if (!granted(p)) need.add(p);
        if (!need.isEmpty()) a.requestPermissions(need.toArray(new String[0]), REQ_MEDIA);
        else {
            a.external = false;
            openAllFiles();
        }
    }

    private void openAllFiles() {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            a.external = true;
            try {
                a.startActivityForResult(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + a.getPackageName())), REQ_ALLFILES);
            } catch (Throwable t) {
                a.startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), REQ_ALLFILES);
            }
        }
    }

    void onPerm(int req, int[] res) {
        if (req == REQ_MEDIA) {
            a.runOnUiThread(new Runnable() {
                public void run() {
                    openAllFiles();
                }
            });
        } else if (req == REQ_NOTIF) {
            Integer id = pending.remove(REQ_NOTIF);
            if (id != null) a.reply(id, true, "null");
        }
    }

    void onResult(int req, int res, Intent data) {
        Integer id = pending.remove(req);
        if (req == REQ_PICK && id != null) {
            JSONArray out = new JSONArray();
            if (res == Activity.RESULT_OK && data != null) {
                ArrayList<Uri> us = new ArrayList<>();
                ClipData cd = data.getClipData();
                if (cd != null) for (int i = 0; i < cd.getItemCount(); i++) us.add(cd.getItemAt(i).getUri());
                else if (data.getData() != null) us.add(data.getData());
                for (Uri u : us) {
                    try {
                        String[] ns = Importer.queryNameSize(a, u);
                        out.put(new JSONObject().put("uri", u.toString()).put("name", ns[0]).put("size", Long.parseLong(ns[1])).put("mime", String.valueOf(a.getContentResolver().getType(u))));
                    } catch (Exception ignored) {
                    }
                }
            }
            a.reply(id, true, out.toString());
        }
    }

    /* ----- login do Google Drive pelo Vertex: abre o navegador e espera o resgate ----- */
    private volatile int signGen = 0;

    private void signIn(final int id, final int slot) {
        final String v = Vault.randomHex(32);
        final String c;
        try {
            c = Vault.hex(java.security.MessageDigest.getInstance("SHA-256").digest(v.getBytes("UTF-8")));
        } catch (Exception e) {
            fail(id, new DriveClient.DriveEx("AUTH", "Erro ao preparar o login."));
            return;
        }
        final int gen = ++signGen;
        a.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    a.external = true;
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(DriveClient.VX + "start?c=" + c));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    a.startActivity(i);
                } catch (Exception e) {
                    fail(id, new DriveClient.DriveEx("AUTH", "Nenhum navegador encontrado para o login do Google."));
                }
            }
        });
        new Thread(new Runnable() {
            @Override
            public void run() {
                long end = System.currentTimeMillis() + 10 * 60000L;
                int erros = 0;
                while (System.currentTimeMillis() < end && gen == signGen) {
                    try {
                        Thread.sleep(2500);
                        JSONObject o = DriveClient.vx("redeem", new JSONObject().put("v", v));
                        if (o.optBoolean("pending")) continue;
                        String rt = o.optString("refresh_token", "");
                        if (rt.isEmpty()) {
                            fail(id, new DriveClient.DriveEx("AUTH", o.optString("error", "Não foi possível conectar.")));
                            return;
                        }
                        String email = o.optString("email", "");
                        if (slot == 2 && email.equalsIgnoreCase(sp("drive").getString("email", "-"))) {
                            fail(id, new DriveClient.DriveEx("AUTH", "Essa é a mesma conta principal. Escolha outra conta Google."));
                            return;
                        }
                        DriveClient.saveRefresh(a, rt, email, slot);
                        a.reply(id, true, new JSONObject().put("email", email).toString());
                        return;
                    } catch (Throwable t) {
                        if (++erros > 20) {
                            fail(id, new DriveClient.DriveEx("NO_NET", "Sem conexão para concluir o login."));
                            return;
                        }
                    }
                }
                if (gen == signGen) fail(id, new DriveClient.DriveEx("AUTH", "Login cancelado ou o tempo acabou."));
            }
        }).start();
    }

    private void bio(final int id) {
        a.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                int can = BiometricManager.from(a).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK | BiometricManager.Authenticators.BIOMETRIC_STRONG);
                if (can != BiometricManager.BIOMETRIC_SUCCESS) {
                    fail(id, new Exception("Biometria não disponível."));
                    return;
                }
                BiometricPrompt p = new BiometricPrompt(a, ContextCompat.getMainExecutor(a), new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) {
                        a.reply(id, true, "{\"ok\":true}");
                    }

                    @Override
                    public void onAuthenticationError(int code, CharSequence msg) {
                        a.reply(id, true, "{\"ok\":false}");
                    }
                });
                p.authenticate(new BiometricPrompt.PromptInfo.Builder().setTitle("Confirmar identidade").setNegativeButtonText("Cancelar")
                        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK | BiometricManager.Authenticators.BIOMETRIC_STRONG).build());
            }
        });
    }

    @SuppressWarnings("deprecation")
    private JSONObject shareInfo() throws Exception {
        Intent i = a.getIntent();
        ArrayList<Uri> us = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(i.getAction())) {
            Uri u = (Uri) i.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) us.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) {
            ArrayList<Uri> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (l != null) us.addAll(l);
        }
        if (us.isEmpty() && i.getClipData() != null) {
            ClipData cd = i.getClipData();
            for (int k = 0; k < cd.getItemCount(); k++) if (cd.getItemAt(k).getUri() != null) us.add(cd.getItemAt(k).getUri());
        }
        JSONArray arr = new JSONArray();
        for (Uri u : us) {
            String[] ns = Importer.queryNameSize(a, u);
            arr.put(new JSONObject().put("uri", u.toString()).put("name", ns[0]).put("size", Long.parseLong(ns[1])).put("mime", String.valueOf(a.getContentResolver().getType(u))));
        }
        return new JSONObject().put("files", arr);
    }

    private static void deleteTree(File f) {
        if (!f.exists()) return;
        File[] fs = f.listFiles();
        if (fs != null) for (File x : fs) deleteTree(x);
        f.delete();
    }
}
