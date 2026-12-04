package br.com.vertex.calendario;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.os.Handler;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Confere a Release "apk-latest" no GitHub e instala por cima do app instalado. */
final class Atualizador {
    private static final String API = "https://api.github.com/repos/waltestemg-sketch/Calend-rio/releases/tags/apk-latest";

    private Atualizador() {
    }

    /* A instalação fecha o app: por isso só acontece depois que o usuário sai dele. */
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static int telas;                 // telas do app visíveis
    static final AtomicInteger OCUPADO = new AtomicInteger(); // importação, backup ou restauração em curso
    private static volatile File pronto;      // APK baixado esperando a hora de instalar

    static void entrou() {
        telas++;
        H.removeCallbacksAndMessages(null);
    }

    static void saiu(Context c) {
        telas = Math.max(0, telas - 1);
        agendar(c.getApplicationContext());
    }

    private static void agendar(final Context c) {
        H.removeCallbacksAndMessages(null);
        if (telas > 0 || pronto == null) return;
        H.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (telas > 0 || pronto == null) return;
                if (OCUPADO.get() > 0) {
                    agendar(c);
                    return;
                }
                final File apk = pronto;
                pronto = null;
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        instalar(c, apk);
                    }
                }).start();
            }
        }, 1500);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("update", Context.MODE_PRIVATE);
    }

    /** O Android exigiu confirmação: na próxima abertura instala com o app na tela. */
    static void pediuConfirmacao(Context c) {
        prefs(c).edit().putBoolean("confirmar", true).apply();
    }

    /** Roda em thread de fundo. Devolve mensagem para o aviso manual. */
    @SuppressWarnings("deprecation")
    static synchronized String verificar(Context c, boolean manual) {
        try {
            int atual = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
            File dir = new File(c.getCacheDir(), "update");
            HttpURLConnection h = (HttpURLConnection) new URL(API).openConnection();
            h.setConnectTimeout(10000);
            h.setReadTimeout(15000);
            h.setRequestProperty("User-Agent", "Calendario");
            h.setRequestProperty("Accept", "application/vnd.github+json");
            if (h.getResponseCode() != 200) return "Não consegui conferir agora (sem internet ou repositório privado).";
            JSONObject o = new JSONObject(lerTudo(h.getInputStream()));
            int nova = 0;
            Matcher m = Pattern.compile("versionCode=(\\d+)").matcher(o.optString("body", ""));
            if (m.find()) nova = Integer.parseInt(m.group(1));
            if (nova <= atual) {
                apagar(dir);
                return "Você já está na versão mais recente.";
            }
            String url = null;
            JSONArray as = o.getJSONArray("assets");
            for (int i = 0; i < as.length(); i++) {
                JSONObject x = as.getJSONObject(i);
                if (x.getString("name").endsWith(".apk")) url = x.getString("browser_download_url");
            }
            if (url == null) return "Versão nova sem arquivo.";
            dir.mkdirs();
            File apk = new File(dir, "Calendario.apk");
            if (versaoDe(c, apk) != nova) {
                File parcial = new File(dir, "baixando.apk");
                baixar(url, parcial);
                if (versaoDe(c, parcial) != nova || !parcial.renameTo(apk)) return "Download incompleto.";
            }
            boolean semPermissao = Build.VERSION.SDK_INT >= 26 && !c.getPackageManager().canRequestPackageInstalls();
            // pedido manual, permissão faltando ou confirmação exigida: precisa ser com o app aberto
            if (manual || semPermissao || prefs(c).getBoolean("confirmar", false)) {
                prefs(c).edit().remove("confirmar").apply();
                return instalar(c, apk);
            }
            pronto = apk;
            final Context app = c.getApplicationContext();
            H.post(new Runnable() {
                @Override
                public void run() {
                    agendar(app);
                }
            });
            return "Versão nova pronta: instala sozinha quando você sair do app.";
        } catch (Throwable t) {
            return "Não consegui conferir agora.";
        }
    }

    @SuppressWarnings("deprecation")
    private static int versaoDe(Context c, File apk) {
        if (!apk.exists()) return -1;
        android.content.pm.PackageInfo p = c.getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
        return p == null ? -1 : p.versionCode;
    }

    private static String instalar(Context c, File apk) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !c.getPackageManager().canRequestPackageInstalls()) {
                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                return "Permita instalar atualizações deste app e tente de novo.";
            }
            PackageInstaller pi = c.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            if (Build.VERSION.SDK_INT >= 31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
            int id = pi.createSession(sp);
            PackageInstaller.Session s = pi.openSession(id);
            try {
                InputStream in = new FileInputStream(apk);
                OutputStream out = s.openWrite("app", 0, apk.length());
                byte[] b = new byte[1 << 16];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
                s.fsync(out);
                out.close();
                in.close();
                Intent r = new Intent(c, InstallReceiver.class).setAction("br.com.vertex.calendario.INSTALL");
                int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                s.commit(PendingIntent.getBroadcast(c, id, r, fl).getIntentSender());
            } catch (Throwable t) {
                s.abandon();
                throw t;
            }
            return "Atualizando…";
        } catch (Throwable t) {
            return "Não consegui instalar: " + t.getMessage();
        }
    }

    private static void baixar(String url, File destino) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "Calendario");
        if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
        InputStream in = c.getInputStream();
        try {
            OutputStream out = new FileOutputStream(destino);
            try {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            } finally {
                out.close();
            }
        } finally {
            in.close();
        }
    }

    private static String lerTudo(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally {
            in.close();
        }
    }

    private static void apagar(File f) {
        if (!f.exists()) return;
        File[] fs = f.listFiles();
        if (fs != null) for (File x : fs) apagar(x);
        f.delete();
    }
}
