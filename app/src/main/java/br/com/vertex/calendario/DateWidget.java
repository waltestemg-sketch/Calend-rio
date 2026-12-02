package br.com.vertex.calendario;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import java.util.Calendar;

/** Widget 1x1 com o dia da semana e o número do dia. */
public class DateWidget extends AppWidgetProvider {
    private static final String[] WD = {"DOM.", "SEG.", "TER.", "QUA.", "QUI.", "SEX.", "SÁB."};

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        for (int id : ids) m.updateAppWidget(id, views(c));
    }

    static RemoteViews views(Context c) {
        Calendar n = Calendar.getInstance();
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_date);
        v.setTextViewText(R.id.w_wd, WD[n.get(Calendar.DAY_OF_WEEK) - 1]);
        v.setTextViewText(R.id.w_day, String.valueOf(n.get(Calendar.DAY_OF_MONTH)));
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(c, 5, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        return v;
    }

    static void updateAll(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, DateWidget.class));
            for (int id : ids) m.updateAppWidget(id, views(c));
        } catch (Throwable ignored) {
        }
    }
}
