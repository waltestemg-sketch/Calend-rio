package br.com.vertex.calendario;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** Mantém o app vivo (aviso fixo) enquanto arquivos são guardados no cofre, mesmo com o app minimizado. */
public class ImportService extends Service {
    private static final String CH = "import";
    private PowerManager.WakeLock wl;

    private static int uso = 0;

    static synchronized void on(Context c) {
        uso++;
        try {
            Intent i = new Intent(c, ImportService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ignored) {
        }
    }

    static synchronized void off(Context c) {
        if (--uso > 0) return;
        uso = 0;
        try {
            c.stopService(new Intent(c, ImportService.class));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26 && nm != null)
                nm.createNotificationChannel(new NotificationChannel(CH, "Guardando arquivos", NotificationManager.IMPORTANCE_LOW));
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH) : new Notification.Builder(this);
            b.setContentTitle("Calendário trabalhando").setContentText("Enviando/guardando arquivos. Não feche até terminar.").setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true);
            Notification n = b.build();
            if (Build.VERSION.SDK_INT >= 29) startForeground(7001, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(7001, n);
            if (wl == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "calendario:import");
                wl.acquire(60 * 60 * 1000L);
            }
        } catch (Throwable ignored) {
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        try {
            if (wl != null && wl.isHeld()) wl.release();
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
