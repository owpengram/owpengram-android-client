package org.telegram.ui;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;

import android.content.SharedPreferences;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.ui.Components.ForegroundDetector;

public class LauncherIconController {
    public static void tryFixLauncherIconIfNeeded() {
        AndroidUtilities.runOnUIThread(LauncherIconController::watchPendingIcon);
        for (LauncherIcon icon : LauncherIcon.values()) {
            if (isEnabled(icon)) {
                return;
            }
        }

        setIcon(LauncherIcon.DEFAULT);
    }

    public static boolean isEnabled(LauncherIcon icon) {
        Context ctx = ApplicationLoader.applicationContext;
        int i = ctx.getPackageManager().getComponentEnabledSetting(icon.getComponentName(ctx));
        return i == PackageManager.COMPONENT_ENABLED_STATE_ENABLED || i == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && icon == LauncherIcon.DEFAULT;
    }

    // OwpenGram: switching the launcher alias while the app is on screen closes it. Android
    // finishes every activity started through a component that gets disabled
    // (wm_finish_activity ... disabled-package), DONT_KILL_APP or not, and the app's task was
    // started through the alias the user is leaving. So the picker only records the choice;
    // the aliases switch once the app has left the screen (1 s later, so that a configuration
    // change's stop/start does not count).
    private static final String PENDING_KEY = "owpg_pending_launcher_icon";
    private static final long APPLY_DELAY_MS = 1000;
    private static boolean listening;
    private static final Runnable applyPending = LauncherIconController::applyPendingIcon;

    /** The icon the picker shows as chosen: a pending choice, else the enabled alias. */
    public static boolean isSelected(LauncherIcon icon) {
        LauncherIcon pending = getPendingIcon();
        return pending != null ? pending == icon : isEnabled(icon);
    }

    /** Chosen in the picker: applied when the app goes to the background. */
    public static void requestIcon(LauncherIcon icon) {
        SharedPreferences prefs = MessagesController.getGlobalMainSettings();
        if (isEnabled(icon) && isOnlyEnabled(icon)) {
            prefs.edit().remove(PENDING_KEY).apply();
            return;
        }
        prefs.edit().putString(PENDING_KEY, icon.name()).apply();
        ForegroundDetector detector = ForegroundDetector.getInstance();
        if (detector == null) {
            setIcon(icon);
            prefs.edit().remove(PENDING_KEY).apply();
            return;
        }
        ensureListener(detector);
        if (detector.isBackground()) {
            AndroidUtilities.cancelRunOnUIThread(applyPending);
            AndroidUtilities.runOnUIThread(applyPending, APPLY_DELAY_MS);
        }
    }

    private static void ensureListener(ForegroundDetector detector) {
        if (listening) {
            return;
        }
        listening = true;
        detector.addListener(new ForegroundDetector.Listener() {
            @Override
            public void onBecameForeground() {
                AndroidUtilities.cancelRunOnUIThread(applyPending);
            }

            @Override
            public void onBecameBackground() {
                AndroidUtilities.cancelRunOnUIThread(applyPending);
                AndroidUtilities.runOnUIThread(applyPending, APPLY_DELAY_MS);
            }
        });
    }

    /** A choice left pending by a process that died on screen waits for the next background. */
    private static void watchPendingIcon() {
        if (getPendingIcon() == null) {
            return;
        }
        ForegroundDetector detector = ForegroundDetector.getInstance();
        if (detector != null) {
            ensureListener(detector);
        }
    }

    private static LauncherIcon getPendingIcon() {
        String name = MessagesController.getGlobalMainSettings().getString(PENDING_KEY, null);
        if (name == null) {
            return null;
        }
        try {
            return LauncherIcon.valueOf(name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean isOnlyEnabled(LauncherIcon icon) {
        for (LauncherIcon i : LauncherIcon.values()) {
            if (i != icon && isEnabled(i)) {
                return false;
            }
        }
        return true;
    }

    private static void applyPendingIcon() {
        ForegroundDetector detector = ForegroundDetector.getInstance();
        if (detector != null && detector.isForeground()) {
            return;
        }
        LauncherIcon icon = getPendingIcon();
        if (icon == null) {
            return;
        }
        try {
            setIcon(icon);
        } catch (Exception e) {
            FileLog.e(e);
        }
        MessagesController.getGlobalMainSettings().edit().remove(PENDING_KEY).apply();
    }

    public static void setIcon(LauncherIcon icon) {
        Context ctx = ApplicationLoader.applicationContext;
        PackageManager pm = ctx.getPackageManager();
        for (LauncherIcon i : LauncherIcon.values()) {
            pm.setComponentEnabledSetting(i.getComponentName(ctx), i == icon ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED :
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
        }
    }

    public enum LauncherIcon {
        // OwpenGram: the picker shows only OwpenGram logos, Default and Dark (black, white chevron)
        // on the Default and Vintage aliases. Aqua, Premium, Turbo and Nox are hidden; their aliases
        // stay in both manifests (a launcher entry must survive an update) but show OwpenGram's
        // default icon. The standalone build replaces the aliases in
        // config/release/AndroidManifest_standalone.xml: keep it in step.
        DEFAULT("DefaultIcon", R.drawable.owpg_icon_bg_light, R.mipmap.ic_launcher_foreground, R.string.AppIconDefault),
        VINTAGE("VintageIcon", R.drawable.owpg_icon_bg_dark, R.mipmap.owpg_icon_dark_foreground, R.string.ThemeDark),
        AQUA("AquaIcon", R.drawable.owpg_icon_bg_light, R.mipmap.ic_launcher_foreground, R.string.AppIconAqua, false, true),
        PREMIUM("PremiumIcon", R.drawable.owpg_icon_bg_light, R.mipmap.ic_launcher_foreground, R.string.AppIconPremium, true, true),
        TURBO("TurboIcon", R.drawable.owpg_icon_bg_light, R.mipmap.ic_launcher_foreground, R.string.AppIconTurbo, true, true),
        NOX("NoxIcon", R.drawable.owpg_icon_bg_light, R.mipmap.ic_launcher_foreground, R.string.AppIconNox, true, true);

        public final String key;
        public final int background;
        public final int foreground;
        public final int title;
        public final boolean premium;
        /** OwpenGram: not offered in the picker. */
        public final boolean hidden;

        private ComponentName componentName;

        public ComponentName getComponentName(Context ctx) {
            if (componentName == null) {
                componentName = new ComponentName(ctx.getPackageName(), "org.telegram.messenger." + key);
            }
            return componentName;
        }

        LauncherIcon(String key, int background, int foreground, int title) {
            this(key, background, foreground, title, false, false);
        }

        LauncherIcon(String key, int background, int foreground, int title, boolean premium, boolean hidden) {
            this.key = key;
            this.hidden = hidden;
            this.background = background;
            this.foreground = foreground;
            this.title = title;
            this.premium = premium;
        }
    }
}
