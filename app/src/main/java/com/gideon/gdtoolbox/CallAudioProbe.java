package com.gideon.gdtoolbox;

import android.media.AudioAttributes;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.util.Log;

import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * STEP 1 - diagnostic probe for WhatsApp call recording.
 * Does WhatsApp call audio go through Java AudioTrack (speaker side) /
 * AudioRecord (mic side)? If these stay silent during a call, WhatsApp
 * uses native AAudio/OpenSL and we need a Zygisk native hook instead.
 *
 * Read results:  su -c "logcat -d -s GDPROBE"
 */
final class CallAudioProbe {

    static final String TAG = "GDPROBE";
    private static final Map<Object, long[]> STATS = new WeakHashMap<Object, long[]>();

    private CallAudioProbe() {}

    static void install(ClassLoader cl, String proc) {
        log("probe installed in process " + proc);

        XposedBridge.hookAllConstructors(AudioTrack.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                log("NEW AudioTrack " + trackInfo((AudioTrack) p.thisObject));
            }
        });
        XposedBridge.hookAllMethods(AudioTrack.class, "write", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                count("TRACK.write", p.thisObject, p.args, p.getResult());
            }
        });

        XposedBridge.hookAllConstructors(AudioRecord.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                log("NEW AudioRecord " + recordInfo((AudioRecord) p.thisObject));
            }
        });
        XposedBridge.hookAllMethods(AudioRecord.class, "read", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                count("RECORD.read", p.thisObject, p.args, p.getResult());
            }
        });

        XposedHelpers.findAndHookMethod("android.media.AudioManager", cl, "setMode", int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        log("AudioManager.setMode(" + p.args[0] + ")  (3=IN_COMMUNICATION, 0=NORMAL)");
                    }
                });
        XposedBridge.hookAllMethods(System.class, "loadLibrary", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                log("loadLibrary " + p.args[0]);
            }
        });
    }

    private static String trackInfo(AudioTrack t) {
        String usage = "?";
        try {
            AudioAttributes a = (AudioAttributes) XposedHelpers.getObjectField(t, "mAttributes");
            if (a != null) usage = a.getUsage() + " (2=VOICE_COMM, 1=MEDIA)";
        } catch (Throwable ignored) {}
        try {
            return "usage=" + usage + " rate=" + t.getSampleRate() + " ch=" + t.getChannelCount()
                    + " fmt=" + t.getAudioFormat() + " id=" + id(t);
        } catch (Throwable e) {
            return "usage=" + usage + " id=" + id(t) + " (info err " + e + ")";
        }
    }

    private static String recordInfo(AudioRecord r) {
        try {
            return "source=" + r.getAudioSource() + " rate=" + r.getSampleRate()
                    + " ch=" + r.getChannelCount() + " fmt=" + r.getAudioFormat() + " id=" + id(r);
        } catch (Throwable e) {
            return "id=" + id(r) + " (info err " + e + ")";
        }
    }

    private static void count(String what, Object inst, Object[] args, Object result) {
        long n = 0;
        if (result instanceof Integer) n = Math.max(0, ((Integer) result).intValue());
        long calls;
        long units;
        synchronized (STATS) {
            long[] s = STATS.get(inst);
            if (s == null) {
                s = new long[2];
                STATS.put(inst, s);
                String buf = (args.length > 0 && args[0] != null) ? args[0].getClass().getSimpleName() : "null";
                String info = (inst instanceof AudioTrack) ? trackInfo((AudioTrack) inst)
                        : recordInfo((AudioRecord) inst);
                log(what + " FIRST buf=" + buf + " result=" + result
                        + " thread=" + Thread.currentThread().getName() + " " + info);
            }
            s[0]++;
            s[1] += n;
            calls = s[0];
            units = s[1];
        }
        if (calls % 500 == 0) {
            log(what + " id=" + id(inst) + " calls=" + calls + " units=" + units);
        }
    }

    private static String id(Object o) {
        return Integer.toHexString(System.identityHashCode(o));
    }

    static void log(String m) {
        Log.i(TAG, m);
        XposedBridge.log(TAG + ": " + m);
    }
}
