package app.buddy.assistant;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

/**
 * The Muse Connect poller: a quiet foreground service that exists only while the switch is on.
 * It asks Joy's focus server about every 45 seconds and, between polls, checks the focus guard
 * locally every 2 seconds (no network). Turning the switch off stops it at once.
 */
public class MuseConnectService extends Service {
    private static final int NOTICE_ID = 4700;
    private volatile boolean running;
    private Thread worker;

    /** Starts or stops the poller to match the switch. Safe to call from anywhere. */
    static void sync(Context c) {
        try {
            if (MuseConnect.enabled(c)) {
                c.startForegroundService(new Intent(c, MuseConnectService.class));
            } else {
                c.stopService(new Intent(c, MuseConnectService.class));
            }
        } catch (Exception ignored) {
            // Android may refuse a background start; opening Buddy or flipping the switch starts it.
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!MuseConnect.enabled(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(NOTICE_ID, MuseConnect.serviceNotice(this),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        if (!running) {
            running = true;
            worker = new Thread(this::loop, "muse-connect");
            worker.setDaemon(true);
            worker.start();
        }
        return START_STICKY;
    }

    private void loop() {
        int tick = 0;
        while (running && MuseConnect.enabled(this)) {
            try {
                if (tick % 23 == 0) MuseConnect.poll(this); // about every 45 seconds
                MuseConnect.guard(this);
            } catch (Exception ignored) {
            }
            tick++;
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                return;
            }
        }
        running = false;
        stopSelf();
    }

    @Override
    public void onDestroy() {
        running = false;
        if (worker != null) worker.interrupt();
        super.onDestroy();
    }

    /** After a restart of the phone, the poller comes back only if Joy left the switch on. */
    public static class Boot extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent intent) {
            if (MuseConnect.enabled(c)) sync(c);
        }
    }
}
