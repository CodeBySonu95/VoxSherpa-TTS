package com.CodeBySonu.VoxSherpa.local.http;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import androidx.annotation.Nullable;
import com.CodeBySonu.VoxSherpa.MainActivity;
import com.CodeBySonu.VoxSherpa.R;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Foreground Service hosting VoxHttpServer.
 * - Uses foregroundServiceType="specialUse" (Android 14+ / API 34+) with PROPERTY_SPECIAL_USE_FGS_SUBTYPE.
 * - Stops cleanly when swiped out of Recent Apps (onTaskRemoved), matching VoxMediaService.
 * - Acquires WifiLock ONLY when LAN mode (0.0.0.0) is enabled.
 * - Does NOT hold a WakeLock while idle (WakeLock is scoped strictly to active synthesis).
 */
public class VoxHttpServerService extends Service {

    private static final String TAG = "VoxHttpServerService";
    private static final String CHANNEL_ID = "vox_local_http_channel";
    private static final int NOTIFY_ID = 9595;

    public static final String ACTION_START = "com.CodeBySonu.VoxSherpa.local.http.ACTION_START";
    public static final String ACTION_STOP = "com.CodeBySonu.VoxSherpa.local.http.ACTION_STOP";
    public static final String ACTION_RESTART = "com.CodeBySonu.VoxSherpa.local.http.ACTION_RESTART";

    public interface ServerObserver {
        void onStateChanged(boolean isRunning, String errorMessage);
        void onLogsChanged(List<String> logs);
    }

    private static final Set<ServerObserver> observers = new CopyOnWriteArraySet<>();
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static volatile VoxHttpServerService activeInstance;
    private static volatile boolean running = false;
    private static volatile String lastError = null;

    private VoxHttpServer httpServer;
    private WifiManager.WifiLock wifiLock;

    public static boolean isRunning() {
        return running;
    }

    public static String getLastError() {
        return lastError;
    }

    public static List<String> getLogsSnapshot() {
        VoxHttpServerService inst = activeInstance;
        if (inst != null && inst.httpServer != null) {
            return inst.httpServer.getLogsSnapshot();
        }
        return Collections.emptyList();
    }

    public static void clearLogs() {
        VoxHttpServerService inst = activeInstance;
        if (inst != null && inst.httpServer != null) {
            inst.httpServer.clearLogs();
        }
    }

    public static void addObserver(ServerObserver observer) {
        if (observer != null) {
            observers.add(observer);
        }
    }

    public static void removeObserver(ServerObserver observer) {
        if (observer != null) {
            observers.remove(observer);
        }
    }

    public static void startServer(Context context) {
        Intent intent = new Intent(context, VoxHttpServerService.class);
        intent.setAction(ACTION_START);
        context.startForegroundService(intent);
    }

    public static void stopServer(Context context) {
        Intent intent = new Intent(context, VoxHttpServerService.class);
        intent.setAction(ACTION_STOP);
        context.startService(intent);
    }

    public static void restartServer(Context context) {
        Intent intent = new Intent(context, VoxHttpServerService.class);
        intent.setAction(ACTION_RESTART);
        context.startForegroundService(intent);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
        createNotificationChannel();
        WavUtils.cleanupStaleTempFiles(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;

        if (ACTION_STOP.equals(action)) {
            shutdownServiceCleanly();
            return START_NOT_STICKY;
        }

        if (ACTION_RESTART.equals(action)) {
            stopServerInternal();
        }

        startServerInternal();
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        Log.i(TAG, "Task removed from Recents — stopping Local HTTP server cleanly");
        shutdownServiceCleanly();
    }

    private void shutdownServiceCleanly() {
        stopServerInternal();
        WavUtils.cleanupStaleTempFiles(this);
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        stopServerInternal();
        WavUtils.cleanupStaleTempFiles(this);
        activeInstance = null;
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_BACKGROUND) {
            new Thread(() -> HttpTtsSynthesizer.getInstance().unloadIfIdle()).start();
        }
    }

    private void startServerInternal() {
        if (httpServer != null && running) {
            updateNotification();
            notifyStateChanged(true, null);
            return;
        }

        int port = HttpServerConfig.getPort(this);
        boolean allowLan = HttpServerConfig.isAllowLan(this);
        String bindHost = allowLan ? "0.0.0.0" : "127.0.0.1";

        // Satisfy Foreground Service contract immediately (specialUse on API 34+, 2-arg on API 30-33)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFY_ID, buildNotification(port, allowLan, true),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFY_ID, buildNotification(port, allowLan, true));
        }

        try {
            VoxHttpServer server = new VoxHttpServer(this, bindHost, port);
            server.setLogListener(logs -> notifyLogsChanged(logs));
            server.start(fi.iki.elonen.NanoHTTPD.SOCKET_READ_TIMEOUT, false);

            this.httpServer = server;
            running = true;
            lastError = null;

            if (allowLan) {
                acquireWifiLock();
            } else {
                releaseWifiLock();
            }

            updateNotification();
            notifyStateChanged(true, null);
            notifyLogsChanged(server.getLogsSnapshot());
            Log.i(TAG, "Local HTTP server started on " + bindHost + ":" + port);

        } catch (IOException e) {
            String msg = "Port " + port + " failed: " + (e.getMessage() != null ? e.getMessage() : "Bind error");
            Log.e(TAG, msg, e);
            stopServerInternal();
            lastError = msg;
            notifyStateChanged(false, msg);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private void stopServerInternal() {
        releaseWifiLock();
        HttpTtsSynthesizer.getInstance().cancelCurrent();
        new Thread(() -> HttpTtsSynthesizer.getInstance().unloadIfIdle()).start();
        if (httpServer != null) {
            try {
                httpServer.setLogListener(null);
                httpServer.stop();
            } catch (Throwable ignored) {
            }
            httpServer = null;
        }
        running = false;
        notifyStateChanged(false, lastError);
        notifyLogsChanged(new ArrayList<>());
    }

    private void acquireWifiLock() {
        if (wifiLock != null && wifiLock.isHeld()) {
            return;
        }
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "VoxSherpa:HttpLanWifiLock");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        } catch (Throwable t) {
            Log.w(TAG, "Unable to acquire WifiLock", t);
        }
    }

    private void releaseWifiLock() {
        if (wifiLock != null) {
            try {
                if (wifiLock.isHeld()) {
                    wifiLock.release();
                }
            } catch (Throwable ignored) {
            }
            wifiLock = null;
        }
    }

    private void createNotificationChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "Local HTTP TTS Server",
                    NotificationManager.IMPORTANCE_LOW
            );
            ch.setDescription("Status notification for the VoxSherpa Local HTTP API");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    private void updateNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            int port = HttpServerConfig.getPort(this);
            boolean allowLan = HttpServerConfig.isAllowLan(this);
            nm.notify(NOTIFY_ID, buildNotification(port, allowLan, running));
        }
    }

    private Notification buildNotification(int port, boolean allowLan, boolean isUp) {
        String urlText = NetworkUtils.buildLoopbackUrl(port);
        if (allowLan) {
            String lanUrl = NetworkUtils.buildLanUrl(port);
            if (lanUrl != null) {
                urlText = lanUrl + " (LAN + Local)";
            } else {
                urlText = urlText + " (LAN enabled)";
            }
        }

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentPending = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent stopIntent = new Intent(this, VoxHttpServerService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(
                this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Action stopAction = new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.icon_pause_circle),
                "Stop Server",
                stopPending
        ).build();

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.icon_workspaces)
                .setContentTitle(isUp ? "VoxSherpa Local HTTP Active" : "Starting Local HTTP...")
                .setContentText(urlText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentPending)
                .addAction(stopAction)
                .build();
    }

    private static void notifyStateChanged(boolean isRunning, String errorMessage) {
        mainHandler.post(() -> {
            for (ServerObserver obs : observers) {
                obs.onStateChanged(isRunning, errorMessage);
            }
        });
    }

    private static void notifyLogsChanged(List<String> logs) {
        mainHandler.post(() -> {
            for (ServerObserver obs : observers) {
                obs.onLogsChanged(logs);
            }
        });
    }
}
