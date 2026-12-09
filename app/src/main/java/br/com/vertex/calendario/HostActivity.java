package br.com.vertex.calendario;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/** Hospeda a tela (HTML) e responde aos arquivos locais, mídias e miniaturas descriptografadas. */
public abstract class HostActivity extends AppCompatActivity {
    static final String HOST = "calendario.local";
    protected WebView web;
    protected Bridge bridge;
    protected boolean external;       // true enquanto um seletor/permissão do sistema está aberto
    private boolean ready;

    protected abstract String startPath();

    @Override
    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.parseColor("#050607"));
        getWindow().setNavigationBarColor(Color.parseColor("#050607"));
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#050607"));
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setSupportZoom(false);
        s.setTextZoom(100);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        bridge = new Bridge(this);
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void call(String method, String args, int id) {
                bridge.call(method, args, id);
            }
        }, "NB");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return true; // nunca sai do app
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return serve(r);
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                ready = true;
            }

            @Override
            @android.annotation.TargetApi(26)
            public boolean onRenderProcessGone(WebView v, android.webkit.RenderProcessGoneDetail d) {
                // sem isto, qualquer queda do motor da tela derruba o app inteiro
                ready = false;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!isFinishing()) recreate();
                    }
                });
                return true;
            }
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (!ready) {
                    finish();
                    return;
                }
                ev("back", "{}");
            }
        });
        web.loadUrl("https://" + HOST + startPath());
    }

    /* ---------- servidor local ---------- */
    private static final Map<String, String> MIME = new HashMap<>();

    static {
        MIME.put("html", "text/html");
        MIME.put("js", "application/javascript");
        MIME.put("css", "text/css");
        MIME.put("svg", "image/svg+xml");
        MIME.put("png", "image/png");
        MIME.put("jpg", "image/jpeg");
        MIME.put("webp", "image/webp");
        MIME.put("json", "application/json");
        MIME.put("woff2", "font/woff2");
    }

    private WebResourceResponse serve(WebResourceRequest r) {
        Uri u = r.getUrl();
        if (!HOST.equals(u.getHost())) return notFound();
        String p = u.getPath();
        if (p == null || p.equals("/")) p = "/index.html";
        try {
            if (p.startsWith("/media/") || p.startsWith("/thumb/")) {
                return media(r, p);
            }
            String path = "www" + p;
            if (path.contains("..")) return notFound();
            InputStream in = getAssets().open(path);
            String ext = p.substring(p.lastIndexOf('.') + 1).toLowerCase();
            String mt = MIME.containsKey(ext) ? MIME.get(ext) : "application/octet-stream";
            WebResourceResponse res = new WebResourceResponse(mt, "UTF-8", in);
            Map<String, String> h = new HashMap<>();
            h.put("Cache-Control", "no-store");
            res.setResponseHeaders(h);
            return res;
        } catch (Throwable e) {
            return notFound();
        }
    }

    private WebResourceResponse notFound() {
        return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
    }

    private WebResourceResponse media(WebResourceRequest r, String p) throws Exception {
        boolean thumb = p.startsWith("/thumb/");
        String id = p.substring(p.lastIndexOf('/') + 1);
        if (!id.matches("[0-9a-f]{16}")) return notFound();
        Vault v = Vault.get(this);
        Map<String, String> h = new HashMap<>();
        h.put("Cache-Control", "no-store");
        h.put("Access-Control-Allow-Origin", "*");
        if (thumb) {
            File t = v.thumb(id);
            if (!t.exists()) return notFound();
            byte[] d = v.decBlob(Vault.readAll(t));
            return new WebResourceResponse("image/jpeg", null, 200, "OK", h, new ByteArrayInputStream(d));
        }
        File f = v.bin(id);
        String mime = v.mimeOf(id);
        if (!f.exists() && mime != null) {
            try {
                DriveClient.ensureLocal(this, id, null); // saiu do aparelho: baixa do Drive
            } catch (Exception ignored) {
            }
        }
        if (!f.exists() || mime == null) return notFound();
        long len = v.plainLength(f);
        h.put("Accept-Ranges", "bytes");
        String range = r.getRequestHeaders().get("Range");
        if (range == null) range = r.getRequestHeaders().get("range");
        if (range != null && range.startsWith("bytes=")) {
            String[] se = range.substring(6).split("-", -1);
            long a = se[0].isEmpty() ? 0 : Long.parseLong(se[0]);
            long e = se.length < 2 || se[1].isEmpty() ? len - 1 : Long.parseLong(se[1]);
            if (se[0].isEmpty() && se.length > 1 && !se[1].isEmpty()) { // últimos N bytes
                a = Math.max(0, len - Long.parseLong(se[1]));
                e = len - 1;
            }
            e = Math.min(e, len - 1);
            if (a > e || a >= len) {
                h.put("Content-Range", "bytes */" + len);
                return new WebResourceResponse(mime, null, 416, "Range Not Satisfiable", h, new ByteArrayInputStream(new byte[0]));
            }
            h.put("Content-Range", "bytes " + a + "-" + e + "/" + len);
            // o proprio WebView avanca ate o inicio do Range: o fluxo comeca no byte 0 e termina no fim pedido
            return new WebResourceResponse(mime, null, 206, "Partial Content", h, v.openRange(f, 0, e));
        }
        h.put("Content-Length", String.valueOf(len));
        return new WebResourceResponse(mime, null, 200, "OK", h, v.openRange(f, 0, len - 1));
    }

    /* ---------- eventos para a tela ---------- */
    void ev(final String name, final String payloadJson) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web != null) web.evaluateJavascript("window.__ev&&window.__ev('" + name + "'," + payloadJson + ")", null);
            }
        });
    }

    void reply(final int id, final boolean ok, final String json) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web != null) web.evaluateJavascript("window.__n&&window.__n(" + id + "," + ok + "," + json + ")", null);
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        Atualizador.entrou();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // seletor de arquivos ou tela de permissão aberta pelo app não contam como "saiu"
        if (!external) Atualizador.saiu(this);
        else saiuPorFora = true;
    }

    private boolean saiuPorFora;

    @Override
    protected void onRestart() {
        super.onRestart();
        if (saiuPorFora) {
            saiuPorFora = false;
            Atualizador.saiu(this); // compensa o entrou() que vem em seguida
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (ready) ev("pause", "{\"ext\":" + external + "}");
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (ready) ev("resume", "{}");
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        external = false;
        bridge.onResult(req, res, data);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        super.onRequestPermissionsResult(req, p, r);
        external = false;
        bridge.onPerm(req, r);
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.removeJavascriptInterface("NB");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    /* ---------- janela ---------- */
    void setLandscape(boolean on) {
        setRequestedOrientation(on ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (on) {
            c.hide(WindowInsetsCompat.Type.systemBars());
            c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        } else c.show(WindowInsetsCompat.Type.systemBars());
    }

    void setSecure(boolean on) {
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }
}
