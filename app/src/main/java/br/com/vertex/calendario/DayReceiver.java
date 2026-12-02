package br.com.vertex.calendario;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Meia-noite, mudança de data/hora e boot: troca o ícone do dia e reagenda os lembretes. */
public class DayReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        Icons.update(c);
        Reminders.schedule(c);
    }
}
