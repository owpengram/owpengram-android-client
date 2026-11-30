/*
 * This is the source code of Telegram for Android v. 1.3.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.messenger;

import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.core.app.NotificationCompat;

import org.telegram.ui.LaunchActivity;

import java.util.Random;

public class NotificationsService extends Service {

    public static final int NOTIFICATION_ID = 36;

    // OwpenGram: the keep-alive notification shows one little face instead of
    // a dry "Keep-Alive Service" title -- owls first (Owpi), then a few friends.
    // A new one is picked every time the service starts.
    private static final String[] FACES = new String[]{
            "{O,o}",
            "{o,O}",
            "(◉Θ◉)",
            "(ʘ‿ʘ)",
            "(⊙v⊙)",
            "(•ө•)",
            "(◕ᴗ◕✿)",
            "(｡◕‿◕｡)",
            "(✿◠‿◠)",
            "(≧◡≦)",
            "•ᴗ•",
            "(˘ω˘)",
            "(=^･ω･^=)",
            "ʕ•ᴥ•ʔ",
            "(っ˘ڡ˘ς)",
            "ヽ(•‿•)ノ",
            "(～￣▽￣)～",
            "¯\\_(ツ)_/¯",
            "(つ✧ω✧)つ",
            "( ˘▽˘)っ♨",
    };

    private static final Random random = new Random();

    @Override
    public void onCreate() {
        super.onCreate();
        ApplicationLoader.postInitApplication();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!ApplicationLoader.isPushServiceEnabled()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        showForegroundNotification();
        return START_STICKY;
    }

    private void showForegroundNotification() {
        NotificationsController.checkPushServiceNotificationsChannel();

        Intent openIntent = new Intent(this, LaunchActivity.class);
        openIntent.setAction(Intent.ACTION_MAIN);
        openIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, NotificationsController.PUSH_SERVICE_NOTIFICATIONS_CHANNEL)
                .setSmallIcon(R.drawable.notification)
                .setContentText(FACES[random.nextInt(FACES.length)])
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setShowWhen(false)
                .setSilent(true);

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID, builder.build());
            }
        } catch (Throwable e) {
            FileLog.e(e);
            try {
                startForeground(NOTIFICATION_ID, builder.build());
            } catch (Throwable e2) {
                FileLog.e(e2);
            }
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        try {
            stopForeground(true);
        } catch (Throwable ignore) {

        }
        if (ApplicationLoader.isPushServiceEnabled()) {
            Intent intent = new Intent("org.telegram.start");
            intent.setPackage(getPackageName());
            sendBroadcast(intent);
        }
    }
}
