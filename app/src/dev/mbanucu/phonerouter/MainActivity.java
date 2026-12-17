package dev.mbanucu.phonerouter;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/** Minimal launcher activity that shows the app name. */
public final class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        text.setText(R.string.app_name);
        setContentView(text);
    }
}
