package com.looplooks.rb;

import android.app.AndroidAppHelper;
import android.content.Context;
import android.content.res.Resources;
import android.content.res.XModuleResources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.Base64;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Hooks HyperOS MiuiGxzwFrameAnimation.decodeBitmap(res, useRawStream) to replace:
 *  - FOD lockscreen / AOD / biometric icons (scaled to match exact stock HyperOS dimensions)
 *  - FOD recognizing unlock animation frames (Creeper 24-frame series, scaled slightly smaller to fit cleanly)
 */
final class FingerprintHook {

    private static final String FRAME_ANIM_CLASS = "com.miui.keyguard.biometrics.fod.MiuiGxzwFrameAnimation";
    private static final int CREEPER_FRAME_COUNT = 24;
    /** Raw Creeper frames are 804x488; scaling by 0.78f (627x381) avoids clipping after GXZW_ANIM_SCALE. */
    private static final float CREEPER_SCALE = 0.78f;

    private static final int TAG_OTHER = -1;
    private static final int TAG_ICON_NORMAL = -2;
    private static final int TAG_ICON_LIGHT = -3;
    private static final int TAG_ICON_AOD = -4;
    private static final int TAG_ICON_BIO_GREY = -5;
    private static final int TAG_ICON_BIO_NORMAL = -6;

    private static final ConcurrentHashMap<Integer, Integer> resTagCache = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, int[]> stockSizeCache = new ConcurrentHashMap<>();

    private static final int[] CREEPER_R_IDS = {
            R.drawable.fp_anim_creeper_1, R.drawable.fp_anim_creeper_2, R.drawable.fp_anim_creeper_3,
            R.drawable.fp_anim_creeper_4, R.drawable.fp_anim_creeper_5, R.drawable.fp_anim_creeper_6,
            R.drawable.fp_anim_creeper_7, R.drawable.fp_anim_creeper_8, R.drawable.fp_anim_creeper_9,
            R.drawable.fp_anim_creeper_10, R.drawable.fp_anim_creeper_11, R.drawable.fp_anim_creeper_12,
            R.drawable.fp_anim_creeper_13, R.drawable.fp_anim_creeper_14, R.drawable.fp_anim_creeper_15,
            R.drawable.fp_anim_creeper_16, R.drawable.fp_anim_creeper_17, R.drawable.fp_anim_creeper_18,
            R.drawable.fp_anim_creeper_19, R.drawable.fp_anim_creeper_20, R.drawable.fp_anim_creeper_21,
            R.drawable.fp_anim_creeper_22, R.drawable.fp_anim_creeper_23, R.drawable.fp_anim_creeper_24
    };

    private static volatile Resources modRes;
    private static volatile int stockNormalResId;
    private static volatile int modFpNormalId;
    private static volatile int modFpLightId;
    private static volatile int modFpAodId;
    private static volatile int[] modCreeperIds;

    private FingerprintHook() {}

    static void init(ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClass(FRAME_ANIM_CLASS, cl);
        int hooked = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!"decodeBitmap".equals(m.getName())) continue;
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length != 2) continue;
            boolean p0Ok = pt[0] == Object.class || pt[0] == int.class || pt[0] == Integer.class;
            boolean p1Ok = pt[1] == boolean.class || pt[1] == Boolean.class;
            if (!p0Ok || !p1Ok) continue;
            m.setAccessible(true);
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        handleDecode(param);
                    } catch (Throwable t) {
                        XposedBridge.log("RoundBattery: fingerprint decode hook failed: " + t);
                    }
                }
            });
            hooked++;
        }
        if (hooked == 0) {
            XposedBridge.log("RoundBattery: MiuiGxzwFrameAnimation.decodeBitmap not found");
        }
    }

    private static void handleDecode(XC_MethodHook.MethodHookParam param) {
        Object arg0 = param.args[0];
        if (arg0 == null) return;
        boolean useRawStream = Boolean.TRUE.equals(param.args[1]);

        MainHook.reloadPrefsIfChanged();
        String fpIcon = MainHook.fpIcon();
        String fpAnim = MainHook.fpAnim();
        boolean iconActive = !Cfg.D_FP_ICON.equals(fpIcon);
        boolean animActive = "creeper".equals(fpAnim);
        if (!iconActive && !animActive) return;

        Context ctx = resolveContext(param.thisObject);
        if (ctx == null) return;
        Resources sysRes = ctx.getResources();
        if (sysRes == null) return;

        // Handle theme animation string paths when Creeper is selected
        if (arg0 instanceof String) {
            if (!animActive || !useRawStream) return;
            int idx = parseThemeAnimFrameIndex((String) arg0);
            if (idx < 0) return;
            Bitmap frame = loadCreeperFrame(ctx, idx);
            if (frame != null) param.setResult(frame);
            return;
        }

        if (!(arg0 instanceof Number)) return;
        int resId = ((Number) arg0).intValue();
        if (resId == 0) return;

        int tag = classifyRes(sysRes, resId);
        if (tag == TAG_OTHER) return;

        if (tag >= 0) {
            if (!animActive) return;
            Bitmap frame = loadCreeperFrame(ctx, tag);
            if (frame != null) param.setResult(frame);
            return;
        }

        if (!iconActive) return;
        boolean isBio = tag == TAG_ICON_BIO_GREY || tag == TAG_ICON_BIO_NORMAL;
        if (isBio && !MainHook.fpBiometric()) return;

        // Match stock HyperOS icon size: use finger_circle_image_normal for normal/light/AOD
        // (stock AOD PNG has transparent padding around the same visible ring diameter),
        // and use the requested resource's own dimensions for biometric icons.
        int sizeRefId = isBio ? resId : getStockNormalResId(sysRes, resId);
        int[] target = getStockIconSize(sysRes, sizeRefId, useRawStream);

        Bitmap raw = loadCustomIconRaw(ctx, fpIcon, tag);
        if (raw == null) return;
        Bitmap fitted = fitToSize(raw, target[0], target[1]);
        if (fitted != null && !fitted.isRecycled()) {
            param.setResult(fitted);
        }
    }

    private static Context resolveContext(Object frameAnim) {
        if (frameAnim != null) {
            try {
                Object c = XposedHelpers.getObjectField(frameAnim, "mContext");
                if (c instanceof Context) return (Context) c;
            } catch (Throwable ignored) {}
        }
        try {
            return AndroidAppHelper.currentApplication();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int getStockNormalResId(Resources sysRes, int fallback) {
        int id = stockNormalResId;
        if (id != 0) return id;
        id = sysRes.getIdentifier("finger_circle_image_normal", "drawable", "com.android.systemui");
        if (id != 0) {
            stockNormalResId = id;
            return id;
        }
        return fallback;
    }

    private static int classifyRes(Resources sysRes, int resId) {
        Integer cached = resTagCache.get(resId);
        if (cached != null) return cached;

        int tag = TAG_OTHER;
        try {
            String name = sysRes.getResourceEntryName(resId);
            if ("finger_circle_image_normal".equals(name)) {
                stockNormalResId = resId;
                tag = TAG_ICON_NORMAL;
            } else if ("finger_circle_image_light".equals(name)) {
                tag = TAG_ICON_LIGHT;
            } else if ("finger_circle_image_aod".equals(name)) {
                tag = TAG_ICON_AOD;
            } else if ("finger_circle_image_grey".equals(name)
                    || "finger_circle_image_grey_enroll".equals(name)
                    || "finger_image_grey".equals(name)) {
                tag = TAG_ICON_BIO_GREY;
            } else if ("finger_image_normal".equals(name)) {
                tag = TAG_ICON_BIO_NORMAL;
            } else if (name != null && name.contains("_recognizing_anim_")) {
                int us = name.lastIndexOf('_');
                if (us > 0 && us + 1 < name.length()) {
                    int n = Integer.parseInt(name.substring(us + 1));
                    if (n >= 1) tag = (n - 1) % CREEPER_FRAME_COUNT;
                }
            }
        } catch (Throwable ignored) {}

        resTagCache.put(resId, tag);
        return tag;
    }

    private static int parseThemeAnimFrameIndex(String path) {
        String lower = path.toLowerCase(java.util.Locale.US);
        if (!lower.contains("gxzw") && !lower.contains("fod") && !lower.contains("recognizing")) {
            return -1;
        }
        int dot = path.lastIndexOf('.');
        int end = dot > 0 ? dot : path.length();
        int start = end;
        while (start > 0 && Character.isDigit(path.charAt(start - 1))) start--;
        if (start == end) return -1;
        try {
            int n = Integer.parseInt(path.substring(start, end));
            return n >= 1 ? (n - 1) % CREEPER_FRAME_COUNT : 0;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static int[] getStockIconSize(Resources sysRes, int refResId, boolean useRawStream) {
        long key = (((long) refResId) << 1) | (useRawStream ? 1L : 0L);
        int[] cached = stockSizeCache.get(key);
        if (cached != null) return cached;

        int w = 0, h = 0;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        if (useRawStream) {
            opts.inJustDecodeBounds = true;
            try (InputStream is = sysRes.openRawResource(refResId)) {
                BitmapFactory.decodeStream(is, null, opts);
                w = opts.outWidth;
                h = opts.outHeight;
            } catch (Throwable ignored) {}
        } else {
            // Decode once to obtain the exact density-scaled pixel size Android uses for draw(resId).
            opts.inSampleSize = 1;
            try {
                Bitmap b = BitmapFactory.decodeResource(sysRes, refResId, opts);
                if (b != null) {
                    w = b.getWidth();
                    h = b.getHeight();
                    b.recycle();
                }
            } catch (Throwable ignored) {}
        }
        int[] res = new int[]{w, h};
        if (w > 0 && h > 0) stockSizeCache.put(key, res);
        return res;
    }

    private static Resources getModuleResources(Context ctx) {
        Resources r = modRes;
        if (r != null) return r;
        try {
            r = ctx.getPackageManager().getResourcesForApplication(Cfg.PKG);
        } catch (Throwable ignored) {}
        if (r == null && MainHook.modulePath != null) {
            try {
                r = XModuleResources.createInstance(MainHook.modulePath, null);
            } catch (Throwable ignored) {}
        }
        if (r != null) modRes = r;
        return r;
    }

    private static int resolveModDrawable(Resources r, String name, int fallbackId) {
        int id = r.getIdentifier(name, "drawable", Cfg.PKG);
        return id != 0 ? id : fallbackId;
    }

    private static Bitmap loadCustomIconRaw(Context ctx, String fpIcon, int tag) {
        if ("imported".equals(fpIcon)) {
            String b64 = MainHook.fpImportData();
            if (b64 == null || b64.isEmpty()) return null;
            try {
                byte[] bytes = Base64.decode(b64, Base64.NO_WRAP);
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inScaled = false;
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            } catch (Throwable t) {
                XposedBridge.log("RoundBattery: decode imported fp failed: " + t);
                return null;
            }
        }
        if (!"custom_rings".equals(fpIcon)) return null;

        Resources r = getModuleResources(ctx);
        if (r == null) return null;
        int id;
        if (tag == TAG_ICON_NORMAL || tag == TAG_ICON_BIO_NORMAL) {
            if (modFpNormalId == 0) modFpNormalId = resolveModDrawable(r, "fp_custom_normal", R.drawable.fp_custom_normal);
            id = modFpNormalId;
        } else if (tag == TAG_ICON_AOD) {
            if (modFpAodId == 0) modFpAodId = resolveModDrawable(r, "fp_custom_aod", R.drawable.fp_custom_aod);
            id = modFpAodId;
        } else {
            if (modFpLightId == 0) modFpLightId = resolveModDrawable(r, "fp_custom_light", R.drawable.fp_custom_light);
            id = modFpLightId;
        }
        if (id == 0) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inScaled = false;
        return BitmapFactory.decodeResource(r, id, opts);
    }

    private static Bitmap loadCreeperFrame(Context ctx, int frameIdx) {
        Resources r = getModuleResources(ctx);
        if (r == null) return null;
        int[] ids = modCreeperIds;
        if (ids == null) {
            ids = new int[CREEPER_FRAME_COUNT];
            for (int i = 0; i < CREEPER_FRAME_COUNT; i++) {
                ids[i] = resolveModDrawable(r, "fp_anim_creeper_" + (i + 1), CREEPER_R_IDS[i]);
            }
            modCreeperIds = ids;
        }
        int id = ids[frameIdx % CREEPER_FRAME_COUNT];
        if (id == 0) return null;

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inScaled = false;
        opts.inMutable = true;
        Bitmap src = BitmapFactory.decodeResource(r, id, opts);
        if (src == null || src.isRecycled()) return null;

        int sw = Math.max(1, Math.round(src.getWidth() * CREEPER_SCALE));
        int sh = Math.max(1, Math.round(src.getHeight() * CREEPER_SCALE));
        return fitToSize(src, sw, sh);
    }

    private static Bitmap fitToSize(Bitmap src, int targetW, int targetH) {
        if (src == null || src.isRecycled()) return null;
        if (targetW <= 0 || targetH <= 0) {
            if (src.isMutable()) return src;
            Bitmap copy = src.copy(Bitmap.Config.ARGB_8888, true);
            src.recycle();
            return copy;
        }
        Bitmap out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        float s = Math.min((float) targetW / src.getWidth(), (float) targetH / src.getHeight());
        float dw = src.getWidth() * s;
        float dh = src.getHeight() * s;
        float left = (targetW - dw) * 0.5f;
        float top = (targetH - dh) * 0.5f;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        canvas.drawBitmap(src, null, new RectF(left, top, left + dw, top + dh), paint);
        src.recycle();
        return out;
    }
}
