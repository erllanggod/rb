package com.looplooks.rb;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.Base64;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;

/**
 * Hooks HyperOS MiuiGxzwFrameAnimation.decodeBitmap(res, useRawStream) to replace:
 *  - FOD lockscreen / AOD / biometric icons (sized flush to MiuiGxzwUtils.GXZW_ICON_WIDTH/HEIGHT)
 *  - FOD recognizing unlock animation frames (Creeper 24-frame series, scaled to fill the anim window cleanly)
 */
final class FingerprintHook {

    private static final String FRAME_ANIM_CLASS = "com.miui.keyguard.biometrics.fod.MiuiGxzwFrameAnimation";
    private static final String GXZW_UTILS_CLASS = "com.miui.keyguard.biometrics.fod.MiuiGxzwUtils";
    private static final int CREEPER_FRAME_COUNT = 24;
    /** Extra 1px per side over GXZW_ICON_WIDTH/HEIGHT so outer ring sits flush on the LHBM light circle. */
    private static final int ICON_FLUSH_PAD_PX = 2;
    /**
     * Raw Creeper frames are 804x488 with ~13-15% transparent side padding.
     * 1.15f (925x561 -> 1096x665 after GXZW_ANIM_SCALE) fills ~95% of the GXZW_ANIM window
     * with visible smoke puffs (~780-810px wide on onyx) while keeping all frames unclipped.
     */
    private static final float CREEPER_SCALE = 1.15f;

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

    private static volatile Field fIconWidth;
    private static volatile Field fIconHeight;
    private static volatile Field fAnimScale;
    private static volatile Field fScreenWidthPx;
    private static volatile Method mCalcIconSize;

    private FingerprintHook() {}

    static void init(XposedInterface xposed, ClassLoader cl) throws Exception {
        initGxzwUtilsReflection(cl);
        Class<?> cls = Reflect.findClass(FRAME_ANIM_CLASS, cl);
        int hooked = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!"decodeBitmap".equals(m.getName())) continue;
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length != 2) continue;
            boolean p0Ok = pt[0] == Object.class || pt[0] == int.class || pt[0] == Integer.class;
            boolean p1Ok = pt[1] == boolean.class || pt[1] == Boolean.class;
            if (!p0Ok || !p1Ok) continue;
            m.setAccessible(true);
            xposed.hook(m).intercept(chain -> {
                try {
                    Bitmap custom = handleDecode(chain.getThisObject(), chain.getArg(0), chain.getArg(1));
                    if (custom != null) return custom;
                } catch (Throwable t) {
                    MainHook.logWarn("fingerprint decode hook failed", t);
                }
                return chain.proceed();
            });
            hooked++;
        }
        if (hooked == 0) {
            MainHook.logWarn("MiuiGxzwFrameAnimation.decodeBitmap not found", null);
        }
    }

    private static Bitmap handleDecode(Object frameAnim, Object arg0, Object arg1) {
        if (arg0 == null) return null;
        boolean useRawStream = Boolean.TRUE.equals(arg1);

        MainHook.reloadPrefsIfChanged();
        String fpIcon = MainHook.fpIcon();
        String fpAnim = MainHook.fpAnim();
        boolean iconActive = !Cfg.D_FP_ICON.equals(fpIcon);
        boolean animActive = "creeper".equals(fpAnim);
        if (!iconActive && !animActive) return null;

        Context ctx = resolveContext(frameAnim);
        if (ctx == null) return null;
        Resources sysRes = ctx.getResources();
        if (sysRes == null) return null;

        // Handle theme animation string paths when Creeper is selected
        if (arg0 instanceof String) {
            if (!animActive || !useRawStream) return null;
            int idx = parseThemeAnimFrameIndex((String) arg0);
            if (idx < 0) return null;
            return loadCreeperFrame(ctx, idx);
        }

        if (!(arg0 instanceof Number)) return null;
        int resId = ((Number) arg0).intValue();
        if (resId == 0) return null;

        int tag = classifyRes(sysRes, resId);
        if (tag == TAG_OTHER) return null;

        if (tag >= 0) {
            if (!animActive) return null;
            return loadCreeperFrame(ctx, tag);
        }

        if (!iconActive) return null;
        boolean isBio = tag == TAG_ICON_BIO_GREY || tag == TAG_ICON_BIO_NORMAL;
        if (isBio && !MainHook.fpBiometric()) return null;

        // Match the actual optical/LHBM sensor light circle (MiuiGxzwUtils.GXZW_ICON_WIDTH/HEIGHT),
        // compensating for GXZW_ANIM_SCALE when HyperOS decodes the background icon with useRawStream=true.
        int sizeRefId = isBio ? resId : getStockNormalResId(sysRes, resId);
        int[] target = getTargetIconSize(ctx, sysRes, sizeRefId, useRawStream);

        Bitmap raw = loadCustomIconRaw(ctx, fpIcon, tag);
        if (raw == null) return null;
        Bitmap fitted = fitVisibleContentToSize(raw, target[0], target[1]);
        return (fitted != null && !fitted.isRecycled()) ? fitted : null;
    }

    private static void initGxzwUtilsReflection(ClassLoader cl) {
        try {
            Class<?> utils = Reflect.findClassIfExists(GXZW_UTILS_CLASS, cl);
            if (utils == null) return;
            fIconWidth = findStaticField(utils, "GXZW_ICON_WIDTH");
            fIconHeight = findStaticField(utils, "GXZW_ICON_HEIGHT");
            fAnimScale = findStaticField(utils, "GXZW_ANIM_SCALE");
            fScreenWidthPx = findStaticField(utils, "SCREEN_WIDTH_PX");
            try {
                Method m = utils.getDeclaredMethod("caculateGxzwIconSize", Context.class);
                m.setAccessible(true);
                mCalcIconSize = m;
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    private static Field findStaticField(Class<?> cls, String name) {
        try {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int getGxzwInt(Field f) {
        if (f == null) return 0;
        try {
            return f.getInt(null);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static float getGxzwAnimScale() {
        Field f = fAnimScale;
        if (f != null) {
            try {
                float s = f.getFloat(null);
                if (s > 0.1f) return s;
            } catch (Throwable ignored) {}
        }
        return 1.0f;
    }

    private static int[] getTargetIconSize(Context ctx, Resources sysRes, int fallbackResId, boolean useRawStream) {
        if (fScreenWidthPx != null && getGxzwInt(fScreenWidthPx) <= 0 && mCalcIconSize != null && ctx != null) {
            try {
                mCalcIconSize.invoke(null, ctx);
            } catch (Throwable ignored) {}
        }
        int w = getGxzwInt(fIconWidth);
        int h = getGxzwInt(fIconHeight);
        if (w > 0 && h > 0) {
            int desiredW = w + ICON_FLUSH_PAD_PX;
            int desiredH = h + ICON_FLUSH_PAD_PX;
            if (useRawStream) {
                float animScale = getGxzwAnimScale();
                desiredW = Math.max(1, Math.round(desiredW / animScale));
                desiredH = Math.max(1, Math.round(desiredH / animScale));
            }
            return new int[]{desiredW, desiredH};
        }
        return getStockIconSize(sysRes, fallbackResId, useRawStream);
    }

    private static Context resolveContext(Object frameAnim) {
        if (frameAnim != null) {
            try {
                Object c = Reflect.getObjectField(frameAnim, "mContext");
                if (c instanceof Context) return (Context) c;
            } catch (Throwable ignored) {}
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) return (Context) app;
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            if (thread != null) {
                Object sysCtx = at.getMethod("getSystemContext").invoke(thread);
                if (sysCtx instanceof Context) return (Context) sysCtx;
            }
        } catch (Throwable ignored) {}
        return null;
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
            MainHook mod = MainHook.instance;
            if (mod != null) {
                r = ctx.getPackageManager().getResourcesForApplication(mod.getModuleApplicationInfo());
            }
        } catch (Throwable ignored) {}
        if (r == null) {
            try {
                r = ctx.getPackageManager().getResourcesForApplication(Cfg.PKG);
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
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            } catch (Throwable t) {
                MainHook.logWarn("decode imported fp failed", t);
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
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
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

    private static Bitmap fitVisibleContentToSize(Bitmap src, int targetW, int targetH) {
        if (src == null || src.isRecycled()) return null;
        if (targetW <= 0 || targetH <= 0) {
            if (src.isMutable()) return src;
            Bitmap copy = src.copy(Bitmap.Config.ARGB_8888, true);
            src.recycle();
            return copy;
        }
        int srcW = src.getWidth();
        int srcH = src.getHeight();
        if (srcW <= 0 || srcH <= 0) return fitToSize(src, targetW, targetH);

        int[] pixels = new int[srcW * srcH];
        src.getPixels(pixels, 0, srcW, 0, 0, srcW, srcH);

        int sMinX = srcW, sMinY = srcH, sMaxX = -1, sMaxY = -1;
        int aMinX = srcW, aMinY = srcH, aMaxX = -1, aMaxY = -1;
        for (int y = 0; y < srcH; y++) {
            int row = y * srcW;
            for (int x = 0; x < srcW; x++) {
                int alpha = (pixels[row + x] >>> 24) & 0xFF;
                if (alpha >= 8) {
                    if (x < aMinX) aMinX = x;
                    if (y < aMinY) aMinY = y;
                    if (x > aMaxX) aMaxX = x;
                    if (y > aMaxY) aMaxY = y;
                    if (alpha >= 64) {
                        if (x < sMinX) sMinX = x;
                        if (y < sMinY) sMinY = y;
                        if (x > sMaxX) sMaxX = x;
                        if (y > sMaxY) sMaxY = y;
                    }
                }
            }
        }

        if (sMaxX < sMinX || sMaxY < sMinY) {
            sMinX = aMinX;
            sMinY = aMinY;
            sMaxX = aMaxX;
            sMaxY = aMaxY;
        }
        if (sMaxX < sMinX || sMaxY < sMinY) {
            return fitToSize(src, targetW, targetH);
        }

        float solidW = (sMaxX - sMinX) + 1;
        float solidH = (sMaxY - sMinY) + 1;
        float cx = (sMinX + sMaxX + 1) * 0.5f;
        float cy = (sMinY + sMaxY + 1) * 0.5f;
        float scale = Math.min(targetW / solidW, targetH / solidH);

        float halfW = Math.max(cx - aMinX, (aMaxX + 1) - cx);
        float halfH = Math.max(cy - aMinY, (aMaxY + 1) - cy);
        int maxCanvasW = Math.max(targetW * 2, 256);
        int maxCanvasH = Math.max(targetH * 2, 256);
        int outW = Math.min(maxCanvasW, Math.max(targetW, (int) Math.ceil(halfW * 2f * scale) + 2));
        int outH = Math.min(maxCanvasH, Math.max(targetH, (int) Math.ceil(halfH * 2f * scale) + 2));
        if ((outW & 1) != 0) outW++;
        if ((outH & 1) != 0) outH++;

        Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        Matrix m = new Matrix();
        m.postTranslate(-cx, -cy);
        m.postScale(scale, scale);
        m.postTranslate(outW * 0.5f, outH * 0.5f);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        canvas.drawBitmap(src, m, paint);
        src.recycle();
        return out;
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
