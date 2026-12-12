package com.looplooks.rb;

import android.app.Notification;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RemoteViews;
import android.widget.TextView;

import androidx.annotation.NonNull;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * Hooks HyperOS SystemUI (checked against MiuiSystemUI 17.03.260226.r) via modern libxposed API 101+:
 *  - MiuiBatteryMeterIconView        (percent outside the icon)  -> ring
 *  - MiuiHollowBatteryMeterIconView  (percent inside the icon)   -> ring with number inside
 *  - MiuiGxzwFrameAnimation          (FOD icon & unlock animation)
 */
public class MainHook extends XposedModule {

    private static final String TAG = "LoopLooks";
    private static final String ICON_VIEW = "com.android.systemui.statusbar.views.MiuiBatteryMeterIconView";
    private static final String HOLLOW_VIEW = "com.android.systemui.statusbar.views.MiuiHollowBatteryMeterIconView";
    private static final String DATE_VIEW = "com.android.systemui.controlcenter.phone.widget.ControlCenterDateView";
    private static final String METER_VIEW = "com.android.systemui.statusbar.views.MiuiBatteryMeterView";

    static volatile MainHook instance;

    private static volatile SharedPreferences remotePrefs;
    private static volatile boolean hookedSystemUi = false;
    private static final SharedPreferences.OnSharedPreferenceChangeListener PREF_LISTENER =
            (prefs, key) -> loadPrefs();

    private static volatile float sizeDp = Cfg.D_SIZE / 10f;
    private static volatile float strokeDp = Cfg.D_STROKE / 10f;
    private static volatile float gapDp = Cfg.D_GAP / 10f;
    private static volatile int trackAlpha = Cfg.D_TRACK;
    private static volatile boolean rotateIcon = Cfg.D_ROTATE;
    private static volatile boolean roundEnds = Cfg.D_ROUND;
    private static volatile int iconStyle = Cfg.D_ICON;           // 0 = ring, 1 = stock icon
    private static volatile boolean percentLeft = Cfg.D_PCT_LEFT;
    private static volatile boolean monoNotif = Cfg.D_MONO;
    private static volatile String fpIcon = Cfg.D_FP_ICON;
    private static volatile String fpAnim = Cfg.D_FP_ANIM;
    private static volatile boolean fpBiometric = Cfg.D_FP_BIOMETRIC;
    private static volatile String fpImportData = "";

    public MainHook() {
        super();
    }

    static String fpIcon() { return fpIcon; }
    static String fpAnim() { return fpAnim; }
    static boolean fpBiometric() { return fpBiometric; }
    static String fpImportData() { return fpImportData; }

    static void logWarn(String msg, Throwable t) {
        MainHook m = instance;
        if (m != null) {
            if (t != null) m.log(Log.WARN, TAG, msg, t);
            else m.log(Log.WARN, TAG, msg);
        } else {
            if (t != null) Log.w(TAG, msg, t);
            else Log.w(TAG, msg);
        }
    }

    static void reloadPrefsIfChanged() {
        loadPrefs();
    }

    private synchronized void initRemotePrefs() {
        if (remotePrefs != null) return;
        try {
            SharedPreferences p = getRemotePreferences(Cfg.FILE);
            remotePrefs = p;
            p.registerOnSharedPreferenceChangeListener(PREF_LISTENER);
            loadPrefs();
        } catch (Throwable t) {
            logWarn("getRemotePreferences failed", t);
        }
    }

    private static void loadPrefs() {
        SharedPreferences p = remotePrefs;
        if (p == null) {
            MainHook m = instance;
            if (m != null) {
                m.initRemotePrefs();
                p = remotePrefs;
            }
        }
        if (p == null) return;
        try {
            sizeDp = p.getInt(Cfg.K_SIZE, Cfg.D_SIZE) / 10f;
            strokeDp = p.getInt(Cfg.K_STROKE, Cfg.D_STROKE) / 10f;
            gapDp = p.getInt(Cfg.K_GAP, Cfg.D_GAP) / 10f;
            trackAlpha = p.getInt(Cfg.K_TRACK, Cfg.D_TRACK);
            rotateIcon = p.getBoolean(Cfg.K_ROTATE, Cfg.D_ROTATE);
            roundEnds = p.getBoolean(Cfg.K_ROUND, Cfg.D_ROUND);
            iconStyle = p.getInt(Cfg.K_ICON, Cfg.D_ICON);
            percentLeft = p.getBoolean(Cfg.K_PCT_LEFT, Cfg.D_PCT_LEFT);
            monoNotif = p.getBoolean(Cfg.K_MONO, Cfg.D_MONO);
            fpIcon = p.getString(Cfg.K_FP_ICON, Cfg.D_FP_ICON);
            fpAnim = p.getString(Cfg.K_FP_ANIM, Cfg.D_FP_ANIM);
            fpBiometric = p.getBoolean(Cfg.K_FP_BIOMETRIC, Cfg.D_FP_BIOMETRIC);
            fpImportData = p.getString(Cfg.K_FP_IMPORT_DATA, "");
        } catch (Throwable t) {
            logWarn("loadPrefs failed", t);
        }
    }

    @Override
    public void onModuleLoaded(@NonNull ModuleLoadedParam param) {
        instance = this;
        initRemotePrefs();
    }

    @Override
    public void onPackageReady(@NonNull PackageReadyParam param) {
        if (!"com.android.systemui".equals(param.getPackageName())) return;
        if (hookedSystemUi) return;
        hookedSystemUi = true;
        instance = this;
        initRemotePrefs();
        loadPrefs();

        ClassLoader cl = param.getClassLoader();
        try {
            hookIcon(Reflect.findClass(ICON_VIEW, cl), false);
        } catch (Throwable t) {
            logWarn("icon view hook failed", t);
        }
        try {
            hookIcon(Reflect.findClass(HOLLOW_VIEW, cl), true);
        } catch (Throwable t) {
            logWarn("hollow view hook failed", t);
        }
        try {
            hookMeter(cl);
        } catch (Throwable t) {
            logWarn("meter view hook failed", t);
        }
        try {
            hookMonoNotif(cl);
        } catch (Throwable t) {
            logWarn("monochrome notification hook failed", t);
        }
        try {
            hookDateView(cl);
        } catch (Throwable t) {
            logWarn("date view hook failed", t);
        }
        try {
            FingerprintHook.init(this, cl);
        } catch (Throwable t) {
            logWarn("fingerprint hook failed", t);
        }
    }

    private static float dp(View v, float value) {
        return value * v.getResources().getDisplayMetrics().density;
    }

    /** Field names: MiuiBatteryMeterIconView uses mLevel, the Kotlin hollow view uses level. */
    private static String f(boolean hollow, String base) {
        if (!hollow) return "m" + base;
        return Character.toLowerCase(base.charAt(0)) + base.substring(1);
    }

    private void hookIcon(Class<?> icon, final boolean hollow) throws Exception {
        Method onMeasure = Reflect.findMethod(icon, "onMeasure", int.class, int.class);
        hook(onMeasure).intercept(chain -> {
            loadPrefs();
            if (iconStyle == 1) {
                // Default icon: leave the stock measure alone.
                return chain.proceed();
            }
            View v = (View) chain.getThisObject();
            // Non-hollow: 1dp left pad + ring + gap on the right (this is the gap to the percent text).
            // Hollow (percent inside the ring): ring + 1dp each side, no gap.
            int w = hollow
                    ? Math.round(dp(v, sizeDp + 2f))
                    : Math.round(dp(v, 1f + sizeDp + gapDp));
            int h = View.MeasureSpec.getSize((Integer) chain.getArg(1));
            Reflect.callSetMeasuredDimension(v, w, h);
            return null;
        });

        Method onDraw = Reflect.findMethod(icon, "onDraw", Canvas.class);
        final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF box = new RectF();
        hook(onDraw).intercept(chain -> {
            if (iconStyle == 1) {
                // Default icon: let the stock onDraw run.
                return chain.proceed();
            }
            try {
                View v = (View) chain.getThisObject();
                Canvas c = (Canvas) chain.getArg(0);
                int level = Reflect.getIntField(v, f(hollow, "Level"));
                int color = pickColor(v, hollow);

                float d = dp(v, sizeDp);
                float sw = dp(v, strokeDp);
                // Percent on the left: the gap sits in front of the ring, mirroring the right-hand layout.
                float cx = hollow ? v.getWidth() / 2f
                        : (percentLeft ? dp(v, gapDp) : dp(v, 1f)) + d / 2f;
                float cy = v.getHeight() / 2f;
                float r = (d - sw) / 2f;
                box.set(cx - r, cy - r, cx + r, cy + r);

                track.setStyle(Paint.Style.STROKE);
                track.setStrokeWidth(sw);
                track.setColor(color);
                track.setAlpha(Math.round(255f * trackAlpha / 100f));

                arc.setStyle(Paint.Style.STROKE);
                arc.setStrokeWidth(sw);
                arc.setColor(color);
                arc.setStrokeCap(roundEnds ? Paint.Cap.ROUND : Paint.Cap.BUTT);

                c.drawArc(box, 0, 360, false, track);
                float sweep = 360f * Math.max(0, Math.min(100, level)) / 100f;
                if (sweep > 0f) c.drawArc(box, -90, sweep, false, arc);

                if (hollow) {
                    String s = String.valueOf(level);
                    float inner = d - 2f * sw;
                    txt.setColor(color);
                    txt.setTypeface(Typeface.DEFAULT_BOLD);
                    txt.setTextAlign(Paint.Align.CENTER);
                    float size = inner * 0.75f;
                    txt.setTextSize(size);
                    float maxW = inner * 0.9f;
                    float tw = txt.measureText(s);
                    if (tw > maxW) txt.setTextSize(size * maxW / tw);
                    Paint.FontMetrics fm = txt.getFontMetrics();
                    c.drawText(s, cx, cy - (fm.ascent + fm.descent) / 2f, txt);
                }
            } catch (Throwable t) {
                logWarn("onDraw failed", t);
            }
            return null;
        });
    }

    // ---- Monochrome status bar notification icons ("Android" notification style) ----
    // On CN-based builds SystemUI ignores that style: the icon code only takes the small-icon path when
    // MiuiConfigs.IS_INTERNATIONAL_BUILD is true (or MIUI optimization is off). The ROM fix forces those
    // two values inside four methods. Here the same values are applied only while those methods run.
    private static final String NOTIF_UTIL = "com.android.systemui.statusbar.notification.utils.NotifImageUtil";
    private static final String NOTIF_WRAPPER = "com.android.systemui.statusbar.notification.row.wrapper.NotificationViewWrapper";
    private static final String NOTIF_BINDER = "com.android.systemui.statusbar.notification.row.NotificationRowContentBinderInjectorImpl";
    private static final String NOTIF_ROW = "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow";
    private static final String NOTIF_EXPANDED = "com.android.systemui.statusbar.notification.ExpandedNotification";
    private static final String MIUI_CONFIGS = "com.miui.utils.configs.MiuiConfigs";

    // Nested or concurrent calls: remember the real value only when the first one enters, put it back when the last leaves.
    private static final Object INTL_LOCK = new Object();
    private static int intlDepth;
    private static boolean intlSaved;
    private static final Object OPT_LOCK = new Object();
    private static int optDepth;
    private static boolean optSaved;

    private void hookMonoNotif(ClassLoader cl) throws Exception {
        final Class<?> cfg = Reflect.findClass(MIUI_CONFIGS, cl);
        final Class<?> notifUtil = Reflect.findClass(NOTIF_UTIL, cl);
        final Class<?> notifWrapper = Reflect.findClass(NOTIF_WRAPPER, cl);
        final Class<?> notifBinder = Reflect.findClass(NOTIF_BINDER, cl);
        final Class<?> notifRow = Reflect.findClass(NOTIF_ROW, cl);
        final Class<?> notifExpanded = Reflect.findClass(NOTIF_EXPANDED, cl);

        final XposedInterface.Hooker forceInternational = chain -> {
            if (!monoNotif) return chain.proceed();
            boolean entered = false;
            try {
                synchronized (INTL_LOCK) {
                    if (intlDepth == 0) {
                        intlSaved = Reflect.getStaticBooleanField(cfg, "IS_INTERNATIONAL_BUILD");
                        Reflect.setStaticBooleanField(cfg, "IS_INTERNATIONAL_BUILD", true);
                    }
                    intlDepth++;
                    entered = true;
                }
            } catch (Throwable t) {
                logWarn("force international failed", t);
            }
            try {
                return chain.proceed();
            } finally {
                if (entered) {
                    try {
                        synchronized (INTL_LOCK) {
                            if (--intlDepth == 0) {
                                Reflect.setStaticBooleanField(cfg, "IS_INTERNATIONAL_BUILD", intlSaved);
                            }
                        }
                    } catch (Throwable t) {
                        logWarn("restore international failed", t);
                    }
                }
            }
        };

        // Status bar icon: small (monochrome) icon instead of the app icon
        Method getSmallIcon = Reflect.findMethod(notifUtil, "getSmallIcon",
                Context.class, StatusBarNotification.class, int.class, boolean.class);
        hook(getSmallIcon).intercept(forceInternational);

        Method shouldSub = Reflect.findMethod(notifUtil, "shouldSubstituteSmallIcon", notifExpanded);
        hook(shouldSub).intercept(forceInternational);

        Constructor<?> wrapperCtor = Reflect.findConstructor(notifWrapper,
                Context.class, View.class, notifRow);
        hook(wrapperCtor).intercept(forceInternational);

        // Notification row: skip the app icon handling that only runs with MIUI optimization on
        Method handleAppIcon = Reflect.findMethod(notifBinder, "handleAppIcon",
                RemoteViews.class, Notification.class, Context.class, boolean.class);
        hook(handleAppIcon).intercept(chain -> {
            if (!monoNotif) return chain.proceed();
            Object sm = null;
            try {
                Object candidate = Reflect.getObjectField(chain.getThisObject(), "settingsManager");
                synchronized (OPT_LOCK) {
                    if (optDepth == 0) {
                        optSaved = Reflect.getBooleanField(candidate, "miuiOptimizationEnabled");
                        Reflect.setBooleanField(candidate, "miuiOptimizationEnabled", false);
                    }
                    optDepth++;
                    sm = candidate;
                }
            } catch (Throwable t) {
                logWarn("force optimization off failed", t);
            }
            try {
                return chain.proceed();
            } finally {
                if (sm != null) {
                    try {
                        synchronized (OPT_LOCK) {
                            if (--optDepth == 0) {
                                Reflect.setBooleanField(sm, "miuiOptimizationEnabled", optSaved);
                            }
                        }
                    } catch (Throwable t) {
                        logWarn("restore optimization failed", t);
                    }
                }
            }
        });
    }

    /**
     * Percent text in front of the icon. MiuiBatteryMeterView is a LinearLayout, but it overrides
     * onLayout and places icon, charging bolt and percent container by hand in a fixed order, so
     * changing the child order does nothing. Instead, after its own layout, re-place the three
     * views as: percent, charging bolt, icon (LTR only).
     */
    private void hookMeter(ClassLoader cl) throws Exception {
        Class<?> meter = Reflect.findClass(METER_VIEW, cl);
        Method onLayout = Reflect.findMethod(meter, "onLayout",
                boolean.class, int.class, int.class, int.class, int.class);
        hook(onLayout).intercept(chain -> {
            Object ret = chain.proceed();
            try {
                if (!percentLeft) return ret;
                ViewGroup m = (ViewGroup) chain.getThisObject();
                if (m.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) return ret;
                Object pc = Reflect.getObjectField(m, "mBatteryPercentContainer");
                Object ch = Reflect.getObjectField(m, "mBatteryChargingView");
                Object dg = Reflect.getObjectField(m, "mBatteryDigitalView");
                int x = m.getPaddingStart();
                for (Object o : new Object[]{pc, ch, dg}) {
                    if (!(o instanceof View)) continue;
                    View v = (View) o;
                    if (v.getVisibility() == View.GONE) continue;
                    int w = v.getMeasuredWidth();
                    v.layout(x, v.getTop(), x + w, v.getBottom());
                    x += w;
                }
            } catch (Throwable t) {
                logWarn("percent left layout failed", t);
            }
            return ret;
        });
    }

    /** Same state -> color order as the stock icon: charging, power save, performance, low, tint. */
    private static int pickColor(View v, boolean hollow) throws Exception {
        if (Reflect.getBooleanField(v, f(hollow, "Charging")))
            return Reflect.getIntField(v, f(hollow, "BatteryChargingColor"));
        if (Reflect.getBooleanField(v, f(hollow, "PowerSave")))
            return Reflect.getIntField(v, f(hollow, "BatteryPowerSaveColor"));
        if (Reflect.getBooleanField(v, f(hollow, "PerformanceMode")))
            return Reflect.getIntField(v, f(hollow, "BatteryPerformanceModeColor"));
        if (Reflect.getBooleanField(v, f(hollow, "Low")))
            return Reflect.getIntField(v, f(hollow, "BatteryLowColor"));
        if (Reflect.getBooleanField(v, f(hollow, "UseTint")))
            return Reflect.getIntField(v, f(hollow, "TintColor"));
        float intensity = Reflect.getFloatField(v, f(hollow, "DarkIntensity"));
        if (!hollow) {
            return intensity > 0.5f
                    ? Reflect.getIntField(v, "mDarkColor")
                    : Reflect.getIntField(v, "mLightColor");
        }
        return intensity > 0.5f ? 0xFF1A1A1A : 0xFFFFFFFF;
    }

    /** Rotation-lock icon right after the date in the control center header (shown only while rotation is locked). */
    private void hookDateView(ClassLoader cl) throws Exception {
        Class<?> date = Reflect.findClass(DATE_VIEW, cl);
        Method onFinishInflate = Reflect.findMethod(date, "onFinishInflate");
        hook(onFinishInflate).intercept(chain -> {
            Object ret = chain.proceed();
            try {
                attachRotateIcon((TextView) chain.getThisObject());
            } catch (Throwable t) {
                logWarn("attachRotateIcon failed", t);
            }
            return ret;
        });
    }

    private static void attachRotateIcon(final TextView tv) {
        final Context ctx = tv.getContext();
        final RotateLockDrawable icon = new RotateLockDrawable(tv);

        final Runnable update = new Runnable() {
            @Override
            public void run() {
                loadPrefs();
                boolean locked = Settings.System.getInt(ctx.getContentResolver(),
                        Settings.System.ACCELEROMETER_ROTATION, 1) == 0;
                if (rotateIcon && locked) {
                    int size = Math.round(tv.getTextSize() * 1.1f);
                    icon.setBounds(0, 0, size, size);
                    tv.setCompoundDrawablesRelative(null, null, icon, null);
                    tv.setCompoundDrawablePadding(Math.round(dp(tv, 4f)));
                } else {
                    tv.setCompoundDrawablesRelative(null, null, null, null);
                }
            }
        };

        final ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override
            public void onChange(boolean selfChange) {
                update.run();
            }
        };

        final Runnable register = new Runnable() {
            @Override
            public void run() {
                ctx.getContentResolver().registerContentObserver(
                        Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION), false, observer);
                update.run();
            }
        };

        tv.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                register.run();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                ctx.getContentResolver().unregisterContentObserver(observer);
            }
        });
        if (tv.isAttachedToWindow()) register.run();
    }
}
