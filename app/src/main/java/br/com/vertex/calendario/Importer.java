package br.com.vertex.calendario;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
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
        if (mime == null || mime.isEmpty()) mime = cr.getType(uri);
        if (mime == null) mime = "application/octet-stream";
        String type = mime.startsWith("video") ? "video" : "image";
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
                deleted = deleteOriginal(ctx, uri, name, total);
            } catch (Throwable ignored) {
            }
        }
        JSONObject r = new JSONObject();
        r.put("id", id);
        r.put("name", name);
        r.put("type", type);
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

    /* ---------- apagar o original ---------- */
    static boolean deleteOriginal(Context c, Uri uri, String name, long size) {
        ContentResolver cr = c.getContentResolver();
        // 1) URI de mídia direta, ou documento de mídia (image:123 / video:123)
        Uri media = toMediaUri(uri);
        if (media != null) {
            String path = dataPath(cr, media);
            try {
                if (cr.delete(media, null, null) > 0) {
                    scan(c, path);
                    return true;
                }
            } catch (Throwable ignored) {
            }
            if (path != null && new File(path).delete()) {
                scan(c, path);
                return true;
            }
        }
        // 2) documento do seletor do sistema
        try {
            if (DocumentsContract.isDocumentUri(c, uri) && DocumentsContract.deleteDocument(cr, uri)) return true;
        } catch (Throwable ignored) {
        }
        // 3) procura no MediaStore pelo nome + tamanho
        if (name != null && size > 0) {
            Cursor q = null;
            try {
                q = cr.query(MediaStore.Files.getContentUri("external"), new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA},
                        MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.SIZE + "=?", new String[]{name, String.valueOf(size)}, null);
                boolean ok = false;
                while (q != null && q.moveToNext()) {
                    long id = q.getLong(0);
                    String path = q.getString(1);
                    Uri u = ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), id);
                    try {
                        if (cr.delete(u, null, null) > 0) {
                            ok = true;
                            scan(c, path);
                            continue;
                        }
                    } catch (Throwable ignored) {
                    }
                    if (path != null && new File(path).delete()) {
                        ok = true;
                        scan(c, path);
                    }
                }
                if (ok) return true;
            } catch (Throwable ignored) {
            } finally {
                if (q != null) q.close();
            }
        }
        return false;
    }

    private static Uri toMediaUri(Uri u) {
        String a = u.getAuthority();
        if ("media".equals(a)) return u;
        if (a != null && a.equals("com.android.providers.media.documents")) {
            try {
                String doc = DocumentsContract.getDocumentId(u); // image:123
                String[] p = doc.split(":");
                long id = Long.parseLong(p[1]);
                Uri base = p[0].equals("video") ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : p[0].equals("image") ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI : null;
                if (base != null) return ContentUris.withAppendedId(base, id);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String dataPath(ContentResolver cr, Uri u) {
        Cursor q = null;
        try {
            q = cr.query(u, new String[]{MediaStore.MediaColumns.DATA}, null, null, null);
            if (q != null && q.moveToFirst()) return q.getString(0);
        } catch (Throwable ignored) {
        } finally {
            if (q != null) q.close();
        }
        return null;
    }

    private static boolean gone(ContentResolver cr, Uri u) {
        try {
            InputStream i = cr.openInputStream(u);
            if (i != null) i.close();
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    private static void scan(Context c, String path) {
        if (path == null) return;
        try {
            MediaScannerConnection.scanFile(c, new String[]{path}, null, null);
        } catch (Throwable ignored) {
        }
    }
}
