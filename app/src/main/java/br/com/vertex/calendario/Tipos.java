package br.com.vertex.calendario;

import java.util.Locale;

/** Descobre o tipo real da mídia (muitos gerenciadores de arquivos mandam tipo genérico). */
final class Tipos {
    private static final String[][] EXT = {
            {"jpg", "image/jpeg"}, {"jpeg", "image/jpeg"}, {"png", "image/png"}, {"gif", "image/gif"}, {"webp", "image/webp"},
            {"bmp", "image/bmp"}, {"heic", "image/heic"}, {"heif", "image/heif"},
            {"mp4", "video/mp4"}, {"m4v", "video/mp4"}, {"mov", "video/quicktime"}, {"mkv", "video/x-matroska"}, {"webm", "video/webm"},
            {"3gp", "video/3gpp"}, {"avi", "video/x-msvideo"}, {"ts", "video/mp2t"},
            {"opus", "audio/ogg"}, {"ogg", "audio/ogg"}, {"oga", "audio/ogg"}, {"mp3", "audio/mpeg"}, {"m4a", "audio/mp4"},
            {"aac", "audio/aac"}, {"wav", "audio/wav"}, {"flac", "audio/flac"}, {"amr", "audio/amr"}, {"wma", "audio/x-ms-wma"},
            {"mid", "audio/midi"}};

    /** null = não é foto, vídeo nem áudio. */
    static String mime(String name, String declared) {
        String d = declared == null ? "" : declared.toLowerCase(Locale.ROOT);
        String ext = name == null ? "" : name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (ext.equals("opus")) return "audio/ogg";
        if (d.startsWith("image/") || d.startsWith("video/") || d.startsWith("audio/")) {
            if (!d.endsWith("/*")) return d;
        }
        for (String[] e : EXT) if (e[0].equals(ext)) return e[1];
        return null;
    }

    static String extensao(String mime) {
        for (String[] e : EXT) if (e[1].equals(mime)) return e[0];
        return mime.startsWith("video/") ? "mp4" : mime.startsWith("audio/") ? "mp3" : "jpg";
    }

    static String tipo(String mime) {
        return mime.startsWith("video/") ? "video" : mime.startsWith("audio/") ? "audio" : "image";
    }
}
