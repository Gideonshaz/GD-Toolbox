package com.gideon.gdtoolbox;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.location.Criteria;
import android.location.Location;
import android.location.LocationManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Built-in fake GPS. Feeds the saved spot to the system as test providers
 * (gps / network / fused) once per second, so no separate Fake GPS app is needed.
 * Requires GD Toolbox to be the selected mock location app (the toggle button does that via root).
 */
public class MockGpsService extends Service {

    public static final String ACTION_STOP = "com.gideon.gdtoolbox.MOCK_STOP";
    private static final String CHANNEL = "gd_mock";
    private static final int NOTIF_ID = 4101;
    private static final String[] PROVIDERS = {
            LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused"
    };

    private HandlerThread thread;
    private Handler handler;
    private LocationManager lm;
    private double lat, lng;
    private boolean started = false;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!started) return;
            try {
                pushLocation();
            } catch (SecurityException e) {
                fail("Not allowed to mock: GD Toolbox is not the selected mock location app.");
                return;
            } catch (Exception e) {
                fail("Mock failed: " + e.getMessage());
                return;
            }
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (started) return START_NOT_STICKY;

        Double[] spot = Prefs.getSpot(this);
        if (spot == null) {
            Prefs.setMockError(this, "No mock spot saved.");
            stopSelf();
            return START_NOT_STICKY;
        }
        lat = spot[0];
        lng = spot[1];

        startForeground(NOTIF_ID, buildNotification());

        lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        try {
            for (String p : PROVIDERS) addProvider(p);
        } catch (SecurityException e) {
            fail("Not allowed to mock: GD Toolbox is not the selected mock location app.");
            return START_NOT_STICKY;
        }

        Prefs.setMockError(this, "");
        started = true;
        thread = new HandlerThread("gd-mock-gps");
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.post(tick);
        return START_NOT_STICKY;
    }

    private void addProvider(String p) {
        try { lm.removeTestProvider(p); } catch (Exception ignore) { }
        try {
            lm.addTestProvider(p, false, false, false, false, true, true, true,
                    Criteria.POWER_LOW, Criteria.ACCURACY_FINE);
            lm.setTestProviderEnabled(p, true);
        } catch (SecurityException se) {
            // gps/network must work; fused is optional (only exists on newer Android)
            if (!"fused".equals(p)) throw se;
        } catch (Exception e) {
            if (!"fused".equals(p)) throw new RuntimeException(e);
        }
    }

    private void pushLocation() {
        for (String p : PROVIDERS) {
            try {
                Location l = new Location(p);
                l.setLatitude(lat);
                l.setLongitude(lng);
                l.setAltitude(5.0);
                l.setAccuracy(5f);
                l.setSpeed(0f);
                l.setBearing(0f);
                l.setTime(System.currentTimeMillis());
                l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
                lm.setTestProviderLocation(p, l);
            } catch (SecurityException se) {
                throw se;
            } catch (Exception e) {
                if (!"fused".equals(p)) throw new RuntimeException(e);
            }
        }
    }

    private void fail(String msg) {
        Prefs.setMockError(this, msg);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        started = false;
        if (handler != null) handler.removeCallbacksAndMessages(null);
        if (thread != null) thread.quitSafely();
        if (lm != null) {
            for (String p : PROVIDERS) {
                try { lm.removeTestProvider(p); } catch (Exception ignore) { }
            }
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Background service",
                NotificationManager.IMPORTANCE_MIN));

        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, MockGpsService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);

        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_manage)
                .setContentTitle("GD Toolbox")
                .setContentText("Running")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build())
                .setOngoing(true)
                .build();
    }

    // ---------- helpers used by MainActivity ----------

    @SuppressWarnings("deprecation")
    public static boolean isRunning(Context c) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        for (ActivityManager.RunningServiceInfo s : am.getRunningServices(Integer.MAX_VALUE)) {
            if (MockGpsService.class.getName().equals(s.service.getClassName())) return true;
        }
        return false;
    }

    private static final String NUM = "(-?\\d{1,3}(?:\\.\\d+)?)";
    private static final Pattern[] SPOT_PATTERNS = {
            Pattern.compile("@" + NUM + ",\\s*" + NUM),
            Pattern.compile("!3d" + NUM + "!4d" + NUM),
            Pattern.compile("[?&](?:q|ll|query|center)=" + NUM + "(?:,|%2C)\\s*" + NUM),
            Pattern.compile("^\\s*" + NUM + "\\s*[,; ]\\s*" + NUM + "\\s*$")
    };

    /** Accepts "lat,lng" or a Google Maps link that contains coordinates. Returns {lat,lng} or null. */
    public static double[] parseSpot(String text) {
        if (text == null) return null;
        for (Pattern p : SPOT_PATTERNS) {
            Matcher m = p.matcher(text.trim());
            if (m.find()) {
                try {
                    double la = Double.parseDouble(m.group(1));
                    double lo = Double.parseDouble(m.group(2));
                    if (la >= -90 && la <= 90 && lo >= -180 && lo <= 180) return new double[]{la, lo};
                } catch (NumberFormatException ignore) { }
            }
        }
        return null;
    }
}
