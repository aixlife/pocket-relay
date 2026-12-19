package kr.local.pocketrelay;

import android.app.*;
import android.content.*;

/** Keep failures independent of the two user-mutable foreground channels. */
final class Issues {
    static final int CAMERA=51, UPLOAD=52, SCAN=53, PREVIEW=54;
    static void register(Context c) {
        c.getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("issues","수집·전송 문제",NotificationManager.IMPORTANCE_DEFAULT));
    }
    static void report(Context c,int id,String message) {
        try {
            register(c);
            NotificationManager manager=c.getSystemService(NotificationManager.class);
            PendingIntent open=PendingIntent.getActivity(c,2,new Intent(c,Main.class),PendingIntent.FLAG_IMMUTABLE);
            manager.notify(id,new Notification.Builder(c,"issues")
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("포켓4 확인 필요").setContentText(message)
                .setStyle(new Notification.BigTextStyle().bigText(message))
                .setOnlyAlertOnce(true).setAutoCancel(true).setContentIntent(open)
                .setCategory(Notification.CATEGORY_ERROR).build());
        } catch (RuntimeException ignored) { /* Notifications must never interrupt a transfer. */ }
    }
    static void clear(Context c,int id) {
        try { c.getSystemService(NotificationManager.class).cancel(id); }
        catch (RuntimeException ignored) {}
    }
}
