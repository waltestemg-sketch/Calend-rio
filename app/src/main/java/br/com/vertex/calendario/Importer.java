package br.com.vertex.calendario;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;

/** Copia para o cofre (criptografado), confere a cópia e só então apaga o original. */
final class Importer {
    interface Events {
        void prog(String phase, long bytes);
    }

    private final Context ctx;
    private final Vault vault;
    volatile boolean cancel;

    Importer(Context c) {
        ctx = c;
        vault = Vault.get(c);
    }

    static String[] queryNameSize(Context c, Uri u) {
        String name = null;
        long size = 0;
        Cursor q = null;
        try {
            q = c.getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null);
            if (q != null && q.moveToFirst()) {
                name = q.getString(0);
                if (!q.isNull(1)) size = q.getLong(1);
            }
        } catch (Exception ignored) {
        } finally {
            if (q != null) q.close();
        }
        if (name == null) {
            String p = u.getLastPathSegment();
            name = p == null ? "arquivo" : p.substring(p.lastIndexOf('/') + 1);
        }
        return new String[]{name, String.valueOf(size)};
    }

    JSONObject run(Uri uri, String name, long size, String mime, boolean delOriginal, final Events ev) throws Exception {
        cancel = false;
        ContentResolver cr = ctx.getContentResolver();
        if (mime == null || mime.isEmpty() || mime.equals("null")) mime = cr.getType(uri);
        mime = Tipos.mime(name, mime);
        if (mime == null) throw new CodeEx("TYPE", "tipo de arquivo não suportado");
        String type = Tipos.tipo(mime);
        final String id = Vault.randomHex(8);
        File tmp = new File(vault.dir, id + ".tmp");
        InputStream in = cr.openInputStream(uri);
        if (in == null) throw new Exception("não foi possível abrir o arquivo");
        String[] enc;
        try {
            ev.prog("copy", 0);
            final long[] last = {0};
            enc = vault.encryptStream(in, tmp, new Vault.Progress() {
                @Override
                public boolean tick(long b) {
                    if (cancel) return false;
                    if (b - last[0] >= 512 * 1024) {
                        last[0] = b;
                        ev.prog("copy", b);
                    }
                    return true;
                }
            });
        } catch (Vault.Cancel c) {
            tmp.delete();
            throw new CodeEx("CANCELED", "cancelado");
        } catch (Exception e) {
            tmp.delete();
            throw e;
        } finally {
            in.close();
        }
        long total = Long.parseLong(enc[0]);
        if (size > 0 && total != size) {
            tmp.delete();
            throw new CodeEx("VERIFY", "tamanho diferente do original");
        }
        // confere: decifra o que foi gravado e compara o hash
        ev.prog("verify", 0);
        String h2;
        try {
            h2 = vault.hashEncrypted(tmp, new Vault.Progress() {
                @Override
                public boolean tick(long b) {
                    return !cancel;
                }
            });
        } catch (Vault.Cancel c) {
            tmp.delete();
            throw new CodeEx("CANCELED", "cancelado");
        }
        if (!h2.equals(enc[1])) {
            tmp.delete();
            throw new CodeEx("VERIFY", "a cópia não confere");
        }
        File fin = vault.bin(id);
        if (!tmp.renameTo(fin)) {
            tmp.delete();
            throw new Exception("não foi possível gravar");
        }
        int[] wh = {0, 0};
        try {
            byte[] th = thumbnail(uri, type, wh);
            if (th != null) Vault.writeBytes(vault.thumb(id), vault.encBlob(th));
        } catch (Throwable ignored) {
        }
        boolean deleted = false;
        if (delOriginal) {
            ev.prog("delete", total);
            try {
                deleted = Apagador.apagar(ctx, uri, name, total, enc[1]);
            } catch (Throwable ignored) {
            }
        }
        JSONObject r = new JSONObject();
        r.put("id", id);
        r.put("name", name);
        r.put("type", type);
        r.put("mime", mime);
        r.put("size", total);
        r.put("w", wh[0]);
        r.put("h", wh[1]);
        r.put("deleted", deleted);
        return r;
    }

    static final class CodeEx extends Exception {
        final String code;

        CodeEx(String code, String msg) {
            super(msg);
            this.code = code;
        }
    }

    /* ---------- miniatura ---------- */
    private byte[] thumbnail(Uri uri, String type, int[] wh) throws Exception {
        if (type.equals("audio")) return null;
        Bitmap bmp = null;
        ContentResolver cr = ctx.getContentResolver();
        if (type.equals("image")) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            InputStream a = cr.openInputStream(uri);
            try {
                BitmapFactory.decodeStream(a, null, o);
            } finally {
                if (a != null) a.close();
            }
            wh[0] = o.outWidth;
            wh[1] = o.outHeight;
            int s = 1;
            while (o.outWidth / (s * 2) >= 384 && o.outHeight / (s * 2) >= 384) s *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = s;
            a = cr.openInputStream(uri);
            try {
                bmp = BitmapFactory.decodeStream(a, null, o);
            } finally {
                if (a != null) a.close();
            }
            if (bmp != null) {
                int rot = 0;
                InputStream b = cr.openInputStream(uri);
                try {
                    int ori = new ExifInterface(b).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
                    rot = ori == 6 ? 90 : ori == 3 ? 180 : ori == 8 ? 270 : 0;
                } catch (Throwable ignored) {
                } finally {
                    if (b != null) b.close();
                }
                if (rot != 0) {
                    Matrix m = new Matrix();
                    m.postRotate(rot);
                    bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                    if (rot == 90 || rot == 270) {
                        int t = wh[0];
                        wh[0] = wh[1];
                        wh[1] = t;
                    }
                }
            }
        } else {
            MediaMetadataRetriever mr = new MediaMetadataRetriever();
            ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "r");
            try {
                mr.setDataSource(pfd.getFileDescriptor());
                bmp = mr.getFrameAtTime(1000000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (bmp == null) bmp = mr.getFrameAtTime(0);
                try {
                    wh[0] = Integer.parseInt(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
                    wh[1] = Integer.parseInt(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
                } catch (Throwable ignored) {
                }
            } finally {
                try {
                    mr.release();
                } catch (Throwable ignored) {
                }
                pfd.close();
            }
        }
        if (bmp == null) return null;
        int w = bmp.getWidth(), h = bmp.getHeight(), mx = Math.max(w, h);
        if (mx > 384) {
            float k = 384f / mx;
            bmp = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)), true);
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, 82, o);
        return o.toByteArray();
    }
}
