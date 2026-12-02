package br.com.vertex.calendario;

import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import androidx.core.app.NotificationCompat;

import org.json.JSONArray;
import org.json.JSONObject;

/** Lembretes dos eventos: guarda a lista (calculada pela tela) e deixa sempre o próximo alarme agendado. */
final class Reminders {
    private Reminders() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("rem", Context.MODE_PRIVATE);
    }

    static void set(Context c, JSONArray alarms, boolean sound, boolean vibrate) {
        sp(c).edit().putString("list", alarms.toString()).putBoolean("sound", sound).putBoolean("vib", vibrate).apply();
        schedule(c);
    }

    static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = PendingIntent.getBroadcast(c, 77, new Intent(c, AlarmReceiver.class), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);
        try {
            JSONArray a = new JSONArray(sp(c).getString("list", "[]"));
            long now = System.currentTimeMillis(), next = Long.MAX_VALUE;
            for (int i = 0; i < a.length(); i++) {
                long t = a.getJSONObject(i).getLong("t");
                if (t > now - 60000 && t < next) next = t;
            }
            if (next != Long.MAX_VALUE) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, Math.max(next, now + 1000), pi);
        } catch (Exception ignored) {
        }
    }

    static void fire(Context c) {
        try {
            JSONArray a = new JSONArray(sp(c).getString("list", "[]"));
            JSONArray rest = new JSONArray();
            long now = System.currentTimeMillis();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                long t = o.getLong("t");
                if (t <= now + 30000) {
                    if (t > now - 6 * 3600000L) notify(c, o);
                } else rest.put(o);
            }
            sp(c).edit().putString("list", rest.toString()).apply();
        } catch (Exception ignored) {
        }
        schedule(c);
    }

    private static void notify(Context c, JSONObject o) {
        boolean sound = sp(c).getBoolean("sound", true), vib = sp(c).getBoolean("vib", false);
        String ch = "ev_" + (sound ? "s" : "m") + (vib ? "v" : "n");
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(ch) == null) {
            NotificationChannel nc = new NotificationChannel(ch, "Lembretes de eventos", sound ? NotificationManager.IMPORTANCE_HIGH : NotificationManager.IMPORTANCE_LOW);
            if (!sound) nc.setSound(null, null);
            nc.enableVibration(vib);
            nm.createNotificationChannel(nc);
        }
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, ch)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(o.optString("title", "Evento"))
                .setContentText(o.optString("text", ""))
                .setContentIntent(pi).setAutoCancel(true)
                .setPriority(sound ? NotificationCompat.PRIORITY_HIGH : NotificationCompat.PRIORITY_LOW);
        if (!sound) b.setSilent(true);
        if (vib) b.setVibrate(new long[]{0, 250, 150, 250});
        try {
            nm.notify((int) (o.optLong("t") % 1000000) + o.optString("id").hashCode(), b.build());
        } catch (SecurityException ignored) {
        }
    }
}
