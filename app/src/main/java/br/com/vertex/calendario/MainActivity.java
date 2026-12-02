package br.com.vertex.calendario;

import android.content.Intent;
import android.os.Bundle;

public class MainActivity extends HostActivity {
    @Override
    protected String startPath() {
        return "/index.html";
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
    }
}
