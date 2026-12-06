package br.com.vertex.calendario;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.os.Environment;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;

/** Devolve um item do cofre para o telefone e confere se a cópia ficou idêntica. */
final class Exportador {
    static JSONObject salvar(Context c, String id, String name) throws Exception {
        Vault v = Vault.get(c);
        File origem = v.bin(id);
        if (!origem.exists()) {
            try {
                DriveClient.ensureLocal(c, id, null);
            } catch (Exception ignored) {
            }
        }
        String mime = v.mimeOf(id);
        if (!origem.exists() || mime == null) throw new Exception("arquivo não encontrado no cofre");
        String tipo = Tipos.tipo(mime);
        String base = tipo.equals("video") ? Environment.DIRECTORY_MOVIES : tipo.equals("audio") ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_PICTURES;
        File pasta = new File(Environment.getExternalStoragePublicDirectory(base), "Restaurados");
        if (!pasta.isDirectory() && !pasta.mkdirs()) throw new Importer.CodeEx("PERM", "sem acesso ao armazenamento");
        String nome = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        while (nome.startsWith(".")) nome = nome.substring(1);
        if (Tipos.mime(nome, null) == null) nome = (nome.isEmpty() ? "arquivo" : nome) + "." + Tipos.extensao(mime);
        int p = nome.lastIndexOf('.');
        String corpo = nome.substring(0, p), ext = nome.substring(p);
        if (corpo.length() > 80) corpo = corpo.substring(0, 80);
        File fim = new File(pasta, corpo + ext);
        for (int n = 1; fim.exists(); n++) fim = new File(pasta, corpo + " (" + n + ")" + ext);
        File parcial = new File(pasta, "." + id + ".parte");
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long total = v.plainLength(origem), gravado = 0;
            InputStream in = v.openRange(origem, 0, total - 1);
            try {
                FileOutputStream out = new FileOutputStream(parcial);
                try {
                    byte[] b = new byte[Vault.CHUNK];
                    int n;
                    while ((n = in.read(b)) > 0) {
                        out.write(b, 0, n);
                        md.update(b, 0, n);
                        gravado += n;
                    }
                    out.getFD().sync();
                } finally {
                    out.close();
                }
            } finally {
                in.close();
            }
            if (gravado != total || !Vault.hex(md.digest()).equals(hash(parcial))) throw new Exception("a cópia não confere");
            if (!parcial.renameTo(fim)) throw new Exception("não foi possível gravar");
        } finally {
            if (parcial.exists()) parcial.delete();
        }
        MediaScannerConnection.scanFile(c, new String[]{fim.getAbsolutePath()}, null, null);
        return new JSONObject().put("path", base + "/Restaurados").put("name", fim.getName());
    }

    /** Copia descriptografada e temporária de um item (para compartilhar); fica em cache/share. */
    static File copiaTemp(Context c, String id, String name, File dir) throws Exception {
        Vault v = Vault.get(c);
        File origem = v.bin(id);
        if (!origem.exists()) {
            try {
                DriveClient.ensureLocal(c, id, null);
            } catch (Exception ignored) {
            }
        }
        String mime = v.mimeOf(id);
        if (!origem.exists() || mime == null) throw new Exception("arquivo não encontrado no cofre");
        String nome = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        while (nome.startsWith(".")) nome = nome.substring(1);
        if (Tipos.mime(nome, null) == null) nome = (nome.isEmpty() ? "arquivo" : nome) + "." + Tipos.extensao(mime);
        int p = nome.lastIndexOf('.');
        String corpo = nome.substring(0, p), ext = nome.substring(p);
        if (corpo.length() > 80) corpo = corpo.substring(0, 80);
        File fim = new File(dir, corpo + ext);
        for (int n = 1; fim.exists(); n++) fim = new File(dir, corpo + " (" + n + ")" + ext);
        long total = v.plainLength(origem);
        InputStream in = v.openRange(origem, 0, total - 1);
        try {
            FileOutputStream out = new FileOutputStream(fim);
            try {
                byte[] b = new byte[Vault.CHUNK];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
            } finally {
                out.close();
            }
        } finally {
            in.close();
        }
        return fim;
    }

    private static String hash(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream in = new FileInputStream(f);
        try {
            byte[] b = new byte[Vault.CHUNK];
            int n;
            while ((n = in.read(b)) > 0) md.update(b, 0, n);
        } finally {
            in.close();
        }
        return Vault.hex(md.digest());
    }
}
