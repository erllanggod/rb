package com.looplooks.rb;

/** Shared keys + defaults (used by both the settings app and the hook). */
public final class Cfg {
    public static final String PKG = "com.looplooks.rb";
    public static final String FILE = "settings";

    public static final String K_SIZE = "size_tenth_dp";      // ring diameter, 0.1 dp units
    public static final String K_STROKE = "stroke_tenth_dp";  // ring thickness, 0.1 dp units
    public static final String K_GAP = "gap_tenth_dp";        // gap ring -> percent text, 0.1 dp units
    public static final String K_TRACK = "track_alpha";       // 0..100
    public static final String K_ROUND = "round_ends";        // boolean: round line ends on the ring
    public static final String K_ROTATE = "rotate_icon";      // boolean: rotation-lock icon next to the date
    public static final String K_ICON = "icon_style";         // int: 0 = ring, 1 = default (stock) icon
    public static final String K_PCT_LEFT = "percent_left";   // boolean: percent text on the left of the icon
    public static final String K_MONO = "mono_notif";         // boolean: monochrome status bar notification icons
    public static final String K_FP_ICON = "fp_icon";         // "default" | "custom_rings" | "imported"
    public static final String K_FP_IMPORT_DATA = "fp_import_data"; // base64 PNG of imported icon
    public static final String K_FP_IMPORT_NAME = "fp_import_name"; // display name of imported icon
    public static final String K_FP_ANIM = "fp_anim";         // "default" | "creeper"
    public static final String K_FP_BIOMETRIC = "fp_biometric"; // boolean: replace icon in biometric prompts

    public static final int D_SIZE = 135;
    public static final int D_STROKE = 20;
    public static final int D_GAP = 20;
    public static final int D_TRACK = 30;
    public static final boolean D_ROTATE = true;
    public static final boolean D_ROUND = true;
    public static final int D_ICON = 0;
    public static final boolean D_PCT_LEFT = false;
    public static final boolean D_MONO = false;
    public static final String D_FP_ICON = "default";
    public static final String D_FP_ANIM = "default";
    public static final boolean D_FP_BIOMETRIC = false;

    private Cfg() {}
}
