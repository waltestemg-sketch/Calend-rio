package br.com.vertex.calendario;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

import java.util.Calendar;

/** Troca o ícone do aplicativo (dia da semana + número do dia) e atualiza o widget. */
final class Icons {
    private Icons() {
    }

    static String aliasFor(Calendar c) {
        return String.format("A_%d_%02d", c.get(Calendar.DAY_OF_WEEK) - 1, c.get(Calendar.DAY_OF_MONTH));
    }

    static void update(Context c) {
        SharedPreferences sp = c.getSharedPreferences("icon", Context.MODE_PRIVATE);
        boolean dyn = sp.getBoolean("dyn", true);
        String want = dyn ? aliasFor(Calendar.getInstance()) : "A_def";
        String have = sp.getString("alias", "A_def");
        if (!want.equals(have) || !sp.contains("alias")) {
            PackageManager pm = c.getPackageManager();
            String pkg = c.getPackageName();
            try {
                pm.setComponentEnabledSetting(new ComponentName(pkg, pkg + "." + want), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
                if (!have.equals(want))
                    pm.setComponentEnabledSetting(new ComponentName(pkg, pkg + "." + have), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
                sp.edit().putString("alias", want).apply();
                // garante que nenhum outro ficou ativo
                for (int w = 0; w < 7; w++)
                    for (int d = 1; d <= 31; d++) {
                        String n = String.format("A_%d_%02d", w, d);
                        if (n.equals(want)) continue;
                        ComponentName cn = new ComponentName(pkg, pkg + "." + n);
                        if (pm.getComponentEnabledSetting(cn) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
                            pm.setComponentEnabledSetting(cn, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
                    }
                if (dyn) {
                    // o ícone padrão (sem data) sai de cena
                    pm.setComponentEnabledSetting(new ComponentName(pkg, pkg + ".A_def"), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
                } else {
                    pm.setComponentEnabledSetting(new ComponentName(pkg, pkg + ".A_def"), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
                }
            } catch (Throwable ignored) {
            }
        }
        DateWidget.updateAll(c);
        scheduleMidnight(c);
    }

    static void setDynamic(Context c, boolean on) {
        SharedPreferences sp = c.getSharedPreferences("icon", Context.MODE_PRIVATE);
        sp.edit().putBoolean("dyn", on).apply();
        update(c);
    }

    static void scheduleMidnight(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        Calendar n = Calendar.getInstance();
        n.add(Calendar.DAY_OF_MONTH, 1);
        n.set(Calendar.HOUR_OF_DAY, 0);
        n.set(Calendar.MINUTE, 0);
        n.set(Calendar.SECOND, 5);
        PendingIntent pi = PendingIntent.getBroadcast(c, 78, new Intent(c, DayReceiver.class).setAction("br.com.vertex.calendario.MIDNIGHT"), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, n.getTimeInMillis(), pi);
    }
}
