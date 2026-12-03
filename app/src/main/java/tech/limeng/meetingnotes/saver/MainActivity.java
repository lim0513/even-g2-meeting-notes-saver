package tech.limeng.meetingnotes.saver;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.Switch;
import android.widget.TextView;

import java.text.DateFormat;
import java.util.Date;

/** 一屏：现在能不能收、文件存在哪、最近存了什么。平时用户不需要打开它 */
public class MainActivity extends Activity {
    private TextView status;
    private TextView last;
    private TextView refused;
    private Switch toggle;
    private boolean updating;

    private final BroadcastReceiver onStatus = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refresh();
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);
        status = findViewById(R.id.status);
        last = findViewById(R.id.last);
        refused = findViewById(R.id.refused);
        toggle = findViewById(R.id.toggle);
        ((TextView) findViewById(R.id.version)).setText(getString(R.string.version_fmt, BuildConfig.VERSION_NAME));

        toggle.setOnCheckedChangeListener((button, on) -> {
            if (updating) return;
            Prefs.setEnabled(this, on);
            if (on) SaverService.start(this);
            else SaverService.stop(this);
            refresh();
        });
        findViewById(R.id.open).setOnClickListener(v -> {
            try {
                startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
            } catch (RuntimeException ignored) {
                // 没有能打开「下载」的 App：不处理，路径已经写在上面
            }
        });

        if (Prefs.enabled(this)) SaverService.start(this);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(SaverService.ACTION_STATUS);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(onStatus, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(onStatus, filter);
        refresh();
    }

    @Override
    protected void onStop() {
        unregisterReceiver(onStatus);
        super.onStop();
    }

    private void refresh() {
        boolean enabled = Prefs.enabled(this);
        updating = true;
        toggle.setChecked(enabled);
        updating = false;

        String err = SaverService.error;
        if (!enabled) status.setText(R.string.status_off);
        else if (err != null) status.setText(getString(R.string.status_error, err));
        else if (SaverService.running) status.setText(R.string.status_on);
        else status.setText(R.string.status_starting);

        String name = Prefs.lastName(this);
        if (name == null) {
            last.setText(R.string.last_none);
        } else {
            String when = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(Prefs.lastAt(this)));
            last.setText(name + "\n" + when);
        }

        String origin = Prefs.refused(this);
        refused.setVisibility(origin == null ? View.GONE : View.VISIBLE);
        if (origin != null) refused.setText(getString(R.string.refused_fmt, origin));
    }
}
