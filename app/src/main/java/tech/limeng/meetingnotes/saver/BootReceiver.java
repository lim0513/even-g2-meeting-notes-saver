package tech.limeng.meetingnotes.saver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** 手机重启、App 更新之后把服务重新起来（用户没关开关的话），不用再手动打开一次 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Prefs.enabled(context)) return;
        try {
            SaverService.start(context);
        } catch (RuntimeException e) {
            // 系统不让从后台起：下次用户打开 App 时会起
            Log.w("Saver", "cannot start after " + intent.getAction(), e);
        }
    }
}
