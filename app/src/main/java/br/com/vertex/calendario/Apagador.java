package br.com.vertex.calendario;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.system.Os;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Apaga o arquivo original depois que a cópia no cofre foi conferida.
 * Gerenciadores de arquivos mandam endereços próprios, então o arquivo real é localizado
 * de várias formas e só é apagado se o conteúdo (SHA-256) for igual ao que foi guardado.
 */
final class Apagador {
    static boolean apagar(Context c, Uri uri, String name, long size, String sha) {
        ContentResolver cr = c.getContentResolver();
        // 1) endereço de mídia do próprio Android
        Uri media = mediaUri(uri);
        if (media != null) {
            String path = coluna(cr, media);
            try {
                if (cr.delete(media, null, null) > 0 && (path == null || !new File(path).exists())) {
                    scan(c, path);
                    return true;
                }
            } catch (Throwable ignored) {
            }
            if (path != null && apagarSeIgual(c, new File(path), size, sha)) return true;
        }
        // 2) arquivo real por trás do endereço recebido
        Set<String> caminhos = new LinkedHashSet<>();
        if ("file".equals(uri.getScheme())) caminhos.add(uri.getPath());
        add(caminhos, peloDescritor(cr, uri));
        add(caminhos, coluna(cr, uri));
        pelosSegmentos(caminhos, uri);
        for (String p : caminhos) if (p != null && apagarSeIgual(c, new File(p), size, sha)) return true;
        // 3) documento do seletor do sistema
        try {
            if (DocumentsContract.isDocumentUri(c, uri) && DocumentsContract.deleteDocument(cr, uri)) return true;
        } catch (Throwable ignored) {
        }
        // 4) procura no armazenamento por nome + tamanho + conteúdo (só apaga se houver um único igual)
        if (name == null || size <= 0) return false;
        List<File> achados = new ArrayList<>();
        procurar(Environment.getExternalStorageDirectory(), name, size, achados, 0);
        File[] volumes = new File("/storage").listFiles();
        if (volumes != null) for (File v : volumes)
            if (!v.getName().equals("emulated") && !v.getName().equals("self")) procurar(v, name, size, achados, 0);
        List<File> iguais = new ArrayList<>();
        for (File f : achados) if (sha.equals(hash(f))) iguais.add(f);
        return iguais.size() == 1 && apagarSeIgual(c, iguais.get(0), size, sha);
    }

    private static void add(Set<String> s, String p) {
        if (p != null) s.add(p);
    }

    private static String peloDescritor(ContentResolver cr, Uri u) {
        try {
            ParcelFileDescriptor fd = cr.openFileDescriptor(u, "r");
            if (fd == null) return null;
            try {
                String p = Os.readlink("/proc/self/fd/" + fd.getFd());
                if (p == null || !p.startsWith("/")) return null;
                return p.replaceFirst("^/(data/media|mnt/user/\\d+/emulated|mnt/pass_through/\\d+/emulated)/(\\d+)/", "/storage/emulated/$2/")
                        .replaceFirst("^/mnt/media_rw/", "/storage/");
            } finally {
                fd.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** Ex.: content://…myfiles…/device_storage/0/Download/video.mp4 */
    private static void pelosSegmentos(Set<String> out, Uri u) {
        try {
            List<String> s = u.getPathSegments();
            String raiz = Environment.getExternalStorageDirectory().getPath();
            for (int i = 0; i < s.size(); i++) {
                StringBuilder b = new StringBuilder(s.get(i));
                for (int k = i + 1; k < s.size(); k++) b.append('/').append(s.get(k));
                String t = b.toString();
                int dois = t.indexOf(':'); // primary:Download/x
                if (dois > 0 && t.startsWith("primary:")) t = t.substring(dois + 1);
                if (t.startsWith("/")) out.add(t);
                else {
                    out.add(raiz + "/" + t);
                    out.add("/storage/" + t);
                    out.add("/" + t);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void procurar(File dir, String name, long size, List<File> out, int nivel) {
        if (nivel > 12 || out.size() > 20) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) {
                if (!(nivel == 0 && f.getName().equals("Android"))) procurar(f, name, size, out, nivel + 1);
            } else if (f.getName().equals(name) && f.length() == size) out.add(f);
        }
        // mídias recebidas por apps de conversa ficam em Android/media
        if (nivel == 0) procurar(new File(dir, "Android/media"), name, size, out, 2);
    }

    private static boolean apagarSeIgual(Context c, File f, long size, String sha) {
        try {
            if (!f.isFile() || f.length() != size) return false;
            String interno = c.getFilesDir().getParentFile().getCanonicalPath();
            if (f.getCanonicalPath().startsWith(interno)) return false;
            if (!sha.equals(hash(f))) return false;
            String path = f.getAbsolutePath();
            if (!f.delete()) {
                c.getContentResolver().delete(MediaStore.Files.getContentUri("external"), MediaStore.MediaColumns.DATA + "=?", new String[]{path});
            }
            if (f.exists()) return false;
            scan(c, path);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String hash(File f) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            InputStream in = new FileInputStream(f);
            try {
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) > 0) md.update(b, 0, n);
            } finally {
                in.close();
            }
            return Vault.hex(md.digest());
        } catch (Throwable t) {
            return null;
        }
    }

    private static Uri mediaUri(Uri u) {
        String a = u.getAuthority();
        if ("media".equals(a)) return u;
        if ("com.android.providers.media.documents".equals(a)) {
            try {
                String[] p = DocumentsContract.getDocumentId(u).split(":");
                Uri base = p[0].equals("video") ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        : p[0].equals("image") ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        : p[0].equals("audio") ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI : null;
                if (base != null) return ContentUris.withAppendedId(base, Long.parseLong(p[1]));
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String coluna(ContentResolver cr, Uri u) {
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

    private static void scan(Context c, String path) {
        if (path == null) return;
        try {
            MediaScannerConnection.scanFile(c, new String[]{path}, null, null);
        } catch (Throwable ignored) {
        }
    }
}
