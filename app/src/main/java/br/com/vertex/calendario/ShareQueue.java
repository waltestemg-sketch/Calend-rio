package br.com.vertex.calendario;

import android.content.Context;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Fila de importação que roda na parte nativa (thread própria + ImportService), sem depender da tela.
 * A tela só consulta o andamento. Sem limite de quantidade nem de tamanho: um arquivo por vez, em streaming.
 * Resultados prontos ficam guardados (criptografados) até a tela registrá-los na galeria.
 */
final class ShareQueue {
    private static final Object LOCK = new Object();
    private static final Object PLOCK = new Object();
    private static ShareQueue cur;

    static final class Item {
        String uri, name, mime, album;
        long size;
        boolean del;
        volatile String st = "wait"; // wait | run | ok | err | canceled
        volatile String msg = "";
        volatile String phase = "";
        volatile long bytes;
        volatile boolean deleted;
    }

    private final Context ctx;
    private final List<Item> items = new ArrayList<>();
    private final Map<String, Integer> keys = new HashMap<>();
    private int next;
    private volatile int curIdx = -1;
    private volatile boolean cancel, finished;
    private volatile Importer imp;

    private ShareQueue(Context c) {
        ctx = c;
    }

    /** Começa (ou continua) uma fila. Chamar de novo com a mesma key não duplica. */
    static JSONObject start(Context c, String key, JSONArray files, boolean del, String album) throws Exception {
        int base;
        synchronized (LOCK) {
            boolean novo = false;
            if (cur == null || cur.finished || cur.cancel) {
                cur = new ShareQueue(c.getApplicationContext());
                novo = true;
            }
            final ShareQueue q = cur;
            Integer b = q.keys.get(key);
            if (b == null) {
                b = q.items.size();
                q.keys.put(key, b);
                for (int i = 0; i < files.length(); i++) {
                    JSONObject f = files.getJSONObject(i);
                    Item it = new Item();
                    it.uri = f.getString("uri");
                    it.name = f.optString("name", "arquivo");
                    it.size = f.optLong("size", 0);
                    it.mime = f.optString("mime", "");
                    it.del = del;
                    it.album = album == null ? "" : album;
                    q.items.add(it);
                }
            }
            base = b;
            if (novo) {
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        q.loop();
                    }
                }, "share-queue");
                t.start();
            }
        }
        JSONObject o = state(c);
        o.put("base", base);
        return o;
    }

    private void loop() {
        Atualizador.OCUPADO.incrementAndGet();
        ImportService.on(ctx);
        try {
            while (true) {
                final Item it;
                synchronized (LOCK) {
                    if (cancel) {
                        for (int i = next; i < items.size(); i++) items.get(i).st = "canceled";
                        next = items.size();
                    }
                    if (next >= items.size()) {
                        finished = true;
                        curIdx = -1;
                        break;
                    }
                    curIdx = next;
                    it = items.get(next++);
                }
                work(it);
            }
        } finally {
            synchronized (LOCK) {
                finished = true;
            }
            ImportService.off(ctx);
            Atualizador.OCUPADO.decrementAndGet();
        }
    }

    private void work(final Item it) {
        it.st = "run";
        it.phase = "copy";
        it.bytes = 0;
        Importer im = new Importer(ctx);
        imp = im;
        try {
            JSONObject r = im.run(Uri.parse(it.uri), it.name, it.size, it.mime, it.del, new Importer.Events() {
                @Override
                public void prog(String phase, long bytes) {
                    it.phase = phase;
                    it.bytes = bytes;
                }
            });
            r.put("album", it.album);
            r.put("added", System.currentTimeMillis());
            it.deleted = r.optBoolean("deleted");
            addPend(r);
            it.st = "ok";
        } catch (Importer.CodeEx e) {
            if ("CANCELED".equals(e.code)) {
                it.st = "canceled";
                it.msg = "Cancelado";
            } else {
                it.st = "err";
                it.msg = e.getMessage() == null ? "Erro" : e.getMessage();
            }
        } catch (Throwable e) {
            it.st = "err";
            it.msg = e.getMessage() == null ? "Erro" : e.getMessage();
        } finally {
            imp = null;
        }
    }

    static void cancel() {
        synchronized (LOCK) {
            if (cur == null) return;
            cur.cancel = true;
            Importer i = cur.imp;
            if (i != null) i.cancel = true;
        }
    }

    /** Andamento + resultados que ainda não foram registrados na galeria. */
    static JSONObject state(Context c) throws Exception {
        JSONObject o = new JSONObject();
        JSONArray arr = new JSONArray();
        synchronized (LOCK) {
            if (cur == null) {
                o.put("finished", true);
            } else {
                o.put("finished", cur.finished);
                o.put("canceled", cur.cancel);
                int ci = cur.curIdx;
                o.put("curIdx", ci);
                if (ci >= 0 && ci < cur.items.size()) {
                    Item it = cur.items.get(ci);
                    o.put("curPhase", it.phase);
                    o.put("curBytes", it.bytes);
                }
                for (Item it : cur.items) {
                    arr.put(new JSONObject().put("st", it.st).put("msg", it.msg).put("del", it.deleted).put("size", it.size));
                }
            }
        }
        o.put("items", arr);
        o.put("pend", readPend(c));
        return o;
    }

    /* ---------- resultados guardados (criptografados) até a tela registrar ---------- */
    private void addPend(JSONObject r) throws Exception {
        synchronized (PLOCK) {
            JSONArray a = readPend(ctx);
            a.put(r);
            Vault.get(ctx).writeText("pend.enc", a.toString());
        }
    }

    static JSONArray readPend(Context c) {
        synchronized (PLOCK) {
            try {
                String s = Vault.get(c).readText("pend.enc");
                return s == null || s.isEmpty() ? new JSONArray() : new JSONArray(s);
            } catch (Exception e) {
                return new JSONArray();
            }
        }
    }

    static void ack(Context c, JSONArray ids) throws Exception {
        synchronized (PLOCK) {
            Set<String> s = new HashSet<>();
            for (int i = 0; i < ids.length(); i++) s.add(ids.getString(i));
            JSONArray a = readPend(c), n = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                if (!s.contains(o.optString("id"))) n.put(o);
            }
            Vault.get(c).writeText("pend.enc", n.toString());
        }
    }
}
