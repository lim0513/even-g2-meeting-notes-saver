package tech.limeng.meetingnotes.saver;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;

/**
 * 前台服务：一直开着 127.0.0.1:47126 等插件发文件。
 * 插件没办法把这个 App 叫起来（Even App 的 WebView 里开不了外链），所以只能常驻；
 * Android 要求常驻的后台服务挂一条通知。
 */
public class SaverService extends Service implements HttpServer.Host {
    static final String ACTION_STATUS = "tech.limeng.meetingnotes.saver.STATUS";
    private static final String ACTION_STOP = "tech.limeng.meetingnotes.saver.STOP";
    private static final String CHANNEL = "receiver";
    private static final int NOTIFICATION_ID = 1;
    private static final String TAG = "Saver";

    /** 给界面看的状态。服务和界面在同一个进程里 */
    static volatile boolean running;
    static volatile String error;

    private HttpServer server;
    private FileSaver saver;

    static void start(Context c) {
        c.startForegroundService(new Intent(c, SaverService.class));
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, SaverService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        saver = new FileSaver(this);
        NotificationChannel channel = new NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // startForegroundService 之后必须很快调 startForeground，停也要先调完再停
        foreground();
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            Prefs.setEnabled(this, false);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (server == null) {
            try {
                server = new HttpServer(HttpServer.PORT, BuildConfig.VERSION_NAME, this);
                server.start();
                running = true;
                error = null;
                Log.i(TAG, "listening on 127.0.0.1:" + HttpServer.PORT);
            } catch (IOException e) {
                running = false;
                error = e.getMessage() == null ? e.toString() : e.getMessage();
                Log.w(TAG, "cannot listen", e);
            }
            foreground();
            notifyUi();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (server != null) server.close();
        server = null;
        running = false;
        error = null;
        notifyUi();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ── HttpServer.Host（在服务的工作线程上被调）────────────────────────

    @Override
    public String save(String name, long length, InputStream body) throws IOException {
        String saved = saver.save(name, length, body);
        Prefs.recordSaved(this, saved);
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification());
        notifyUi();
        return saved;
    }

    @Override
    public void refused(String origin) {
        Prefs.recordRefused(this, origin);
        notifyUi();
    }

    @Override
    public void log(String line) {
        Log.i(TAG, line);
    }

    // ── 通知 ────────────────────────────────────────────────────────────

    private void foreground() {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification());
        }
    }

    private Notification notification() {
        String last = Prefs.lastName(this);
        String title = error != null ? getString(R.string.status_error, error) : getString(R.string.notif_title);
        String text = last != null ? getString(R.string.notif_last, last) : getString(R.string.notif_text);
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, SaverService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, getString(R.string.notif_stop), stop).build())
                .build();
    }

    private void notifyUi() {
        sendBroadcast(new Intent(ACTION_STATUS).setPackage(getPackageName()));
    }
}
