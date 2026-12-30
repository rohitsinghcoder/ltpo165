package com.ltpo165.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class Prefs {
    public static final String FILE = "ltpo165_prefs";

    public static final int RATE_120 = 3;
    public static final int RATE_144 = 4;
    public static final int RATE_165 = 7;

    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_ALL_APPS = "all_apps";
    private static final String KEY_PEAK_RATE = "peak_rate_id";
    private static final String KEY_IDLE_MS = "idle_timeout_ms";
    private static final String KEY_SHOW_PILL = "show_pill";
    private static final String KEY_NEVER_PARK_GAMES = "never_park_games";
    private static final String KEY_SKIP_CAMERA = "skip_camera";
    private static final String KEY_LOW_BRIGHT_GUARD = "low_bright_guard";
    private static final String KEY_LOW_BRIGHT_LEVEL = "low_bright_level";
    private static final String KEY_ARMED_APPS = "armed_apps";
    private static final String KEY_EXCLUDED_APPS = "excluded_apps";

    // Major UPI & Indian/Global banking apps — always yielded to stock LTPO with pill hidden.
    private static final Set<String> PAYMENT_PACKAGES = new HashSet<>(Arrays.asList(
            "com.google.android.apps.nbu.paisa.user",     // Google Pay India
            "com.google.android.apps.walletnfcrel",       // Google Wallet
            "com.phonepe.app",                            // PhonePe
            "net.one97.paytm",                            // Paytm
            "in.org.npci.upiapp",                         // BHIM
            "com.dreamplug.androidapp",                   // CRED
            "com.axis.mobile",                            // Axis Mobile
            "com.axis.mobile.business",                   // Axis Business
            "com.freecharge.android",                     // Freecharge
            "com.snapwork.hdfc",                          // HDFC Bank
            "com.hdfcbank.android.now",                   // HDFC Bank Now
            "com.hdfcbank.payzapp",                       // PayZapp
            "com.sbi.lotusintouch",                       // YONO SBI
            "com.sbi.SBIFreedomPlus",                     // YONO Lite SBI
            "com.sbi.upi",                                // BHIM SBI Pay
            "com.csam.icici.bank.imobile",                // iMobile Pay
            "com.icicibank.pockets",                      // Pockets
            "com.msf.kbank.mobile",                       // Kotak Mobile Banking
            "com.kotak811mobilebankingapp.insta",         // Kotak 811
            "com.idfcfirstbank.optimus",                  // IDFC FIRST
            "com.fss.indus",                              // IndusMobile
            "com.indusind.indie",                         // INDIE
            "com.bankofbaroda.mconnect",                  // bob World
            "com.canarabank.mobility",                    // Canara ai1
            "com.Version1",                               // PNB ONE
            "com.fedmobile",                              // FedMobile
            "in.irisbyyes.app",                           // IRIS by YES BANK
            "com.rblbank.mobank",                         // RBL MoBank
            "com.ausmallfinancebank.amb",                 // AU 0101
            "com.scb.breezebanking.in",                   // SC Mobile India
            "in.hsbc.hsbcindia",                          // HSBC India
            "com.americanexpress.android.acctsvcs.in",    // Amex India
            "money.super.payments",                       // super.money
            "com.naviapp",                                // Navi
            "com.mobikwik_new",                           // MobiKwik
            "money.jupiter",                              // Jupiter
            "com.epifi.paisa",                            // Fi Money
            "com.onecard.app",                            // OneCard
            "indwin.c3.shareapp",                         // slice
            "com.sliceit",                                // slice (new)
            "com.bharatpe.app",                           // BharatPe
            "com.sbicard.android",                        // SBI Card
            "com.axis.netsecure",                         // Axis NetSecure
            "com.phonepe.app.business",                   // PhonePe Business
            "com.paytm.business",                         // Paytm for Business
            "in.gokiwi.kiwi",                             // Kiwi UPI
            "com.fampay.in",                              // FamPay
            "com.postpe.app",                             // PostPe
            "com.lcode.ucoupi",                           // UCO UPI
            "com.enstage.wibmo.hdfc",                     // HDFC PayZapp / Wibmo
            "com.paypal.android.p2pmobile",               // PayPal
            "com.revolut.revolut",                        // Revolut
            "com.samsung.android.spay",                   // Samsung Pay
            "com.samsung.android.spaymini",               // Samsung Pay Mini
            "com.nextbillion.groww",                      // Groww
            "com.zerodha.kite3",                          // Zerodha Kite
            "com.zerodha.coin",                           // Zerodha Coin
            "com.digilocker.android",                     // DigiLocker
            "in.gov.uidai.mAadhaarPlus",                  // mAadhaar
            "com.paytmmoney",                             // Paytm Money
            "com.icici.direct",                           // ICICI Direct
            "com.kotak.neo",                              // Kotak Neo
            "in.upstox.app",                              // Upstox
            "in.upstox.pro",                              // Upstox Pro
            "com.msf.angelmobile",                        // Angel One
            "in.indwealth",                               // INDmoney
            "com.dhan.live",                              // Dhan
            "com.sbi.yonobusiness",                       // YONO Business
            "com.infrasoft.uboi",                         // Union Bank Vyom
            "com.boi.ua.android",                         // BOI Mobile
            "com.iexceed.ib.indsmart",                    // IndSMART
            "com.fss.iob6",                               // IOB Mobile
            "com.snapwork.IDBI",                          // IDBI GO Mobile+
            "com.iexceed.appzillon.ippbMB",               // IPPB Mobile Banking
            "com.federal.fedbook",                        // FedBook
            "com.fss.pnbpsp",                             // BHIM PNB
            "org.altruist.BajajExperia",                  // Bajaj Finserv
            "com.jio.jiofinance",                         // JioFinance
            "com.tatadigital.tcp",                        // Tata Neu
            "com.cheq.android",                           // CheQ
            "com.popclub.android"                         // POP UPI
    ));

    private Prefs() {}

    public static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context ctx) {
        return sp(ctx).getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(KEY_ENABLED, v).apply();
    }

    public static boolean isAllApps(Context ctx) {
        return sp(ctx).getBoolean(KEY_ALL_APPS, true);
    }

    public static void setAllApps(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(KEY_ALL_APPS, v).apply();
    }

    public static int getPeakRateId(Context ctx) {
        int id = sp(ctx).getInt(KEY_PEAK_RATE, RATE_165);
        return (id == RATE_144 || id == RATE_165) ? id : RATE_165;
    }

    public static void setPeakRateId(Context ctx, int rateId) {
        sp(ctx).edit().putInt(KEY_PEAK_RATE, rateId).apply();
    }

    public static int rateIdToHz(int rateId) {
        if (rateId == RATE_144) return 144;
        if (rateId == RATE_120) return 120;
        return 165;
    }

    public static long getIdleTimeoutMs(Context ctx) {
        return sp(ctx).getLong(KEY_IDLE_MS, 2000L);
    }

    public static void setIdleTimeoutMs(Context ctx, long ms) {
        sp(ctx).edit().putLong(KEY_IDLE_MS, ms).apply();
    }

    // Off by default so SYSTEM_ALERT_WINDOW is never needed unless user explicitly opts in.
    public static boolean isShowPill(Context ctx) {
        return sp(ctx).getBoolean(KEY_SHOW_PILL, false);
    }

    public static void setShowPill(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(KEY_SHOW_PILL, v).apply();
    }

    public static boolean isNeverParkGames(Context ctx) {
        return sp(ctx).getBoolean(KEY_NEVER_PARK_GAMES, true);
    }

    public static void setNeverParkGames(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(KEY_NEVER_PARK_GAMES, v).apply();
    }

    public static boolean isSkipCamera(Context ctx) {
        return sp(ctx).getBoolean(KEY_SKIP_CAMERA, true);
    }

    public static void setSkipCamera(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(KEY_SKIP_CAMERA, v).apply();
    }

    public static boolean isLowBrightGuard(Context ctx) {
        return sp(ctx).getBoolean(KEY_LOW_BRIGHT_GUARD, false);
    }

    public static void setLowBrightGuard(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(KEY_LOW_BRIGHT_GUARD, v).apply();
    }

    public static int getLowBrightThreshold(Context ctx) {
        return sp(ctx).getInt(KEY_LOW_BRIGHT_LEVEL, 50);
    }

    public static Set<String> getArmedApps(Context ctx) {
        Set<String> s = sp(ctx).getStringSet(KEY_ARMED_APPS, null);
        if (s == null) return new HashSet<>();
        return new HashSet<>(s);
    }

    public static void setArmedApps(Context ctx, Set<String> pkgs) {
        sp(ctx).edit().putStringSet(KEY_ARMED_APPS, new HashSet<>(pkgs)).apply();
    }

    public static Set<String> getExcludedApps(Context ctx) {
        Set<String> s = sp(ctx).getStringSet(KEY_EXCLUDED_APPS, null);
        if (s == null) return new HashSet<>();
        return new HashSet<>(s);
    }

    public static void setExcludedApps(Context ctx, Set<String> pkgs) {
        sp(ctx).edit().putStringSet(KEY_EXCLUDED_APPS, new HashSet<>(pkgs)).apply();
    }

    static boolean eligible(String pkg, String self, boolean payment, boolean skipCamera,
                            boolean allApps, Set<String> excluded, Set<String> selected) {
        if (payment || (skipCamera && isCameraPackage(pkg))) return false;
        // If Usage Access disappears, never silently bypass a user-defined restriction.
        if (pkg == null || pkg.isEmpty()) return allApps && excluded.isEmpty();
        return allApps ? !excluded.contains(pkg) : pkg.equals(self) || selected.contains(pkg);
    }

    public static boolean isCameraPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String lower = pkg.toLowerCase(Locale.ROOT);
        return lower.equals("com.oplus.camera")
                || lower.equals("com.oneplus.camera")
                || lower.equals("com.android.camera")
                || lower.equals("com.android.camera2")
                || lower.contains(".camera")
                || lower.contains("googlecamera")
                || lower.equals("org.codeaurora.snapcam")
                || lower.equals("net.sourceforge.opencamera")
                || lower.equals("com.blackmagicdesign.android.blackmagiccam")
                || lower.equals("com.riseupgames.proshot2")
                || lower.equals("com.motioncam.pro");
    }

    public static boolean isPaymentPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (PAYMENT_PACKAGES.contains(pkg)) return true;
        String lower = pkg.toLowerCase(Locale.ROOT);
        return lower.contains("bank")
                || lower.contains(".upi")
                || lower.contains("paisa")
                || lower.contains("payzapp")
                || lower.contains("imobile");
    }

    public static boolean isPaymentComponent(String pkg, String cls) {
        if (isPaymentPackage(pkg)) return true;
        if (cls == null || cls.isEmpty()) return false;
        String lower = cls.toLowerCase(Locale.ROOT);
        return lower.contains("org.npci.upi.")
                || lower.contains("com.whatsapp.payments.")
                || lower.contains("indiaupi");
    }
}
