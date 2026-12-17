package org.telegram.ui;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;

public class LauncherIconController {
    public static void tryFixLauncherIconIfNeeded() {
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
