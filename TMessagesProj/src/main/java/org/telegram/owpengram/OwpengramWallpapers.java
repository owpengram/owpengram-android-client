package org.telegram.owpengram;

import android.content.SharedPreferences;
import android.text.TextUtils;

import org.json.JSONObject;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.UserConfig;
import org.telegram.utils.wallpaper.WallpaperFiles;

import java.util.ArrayList;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * OwpenGram: the default chat wallpaper ("Change Chat Wallpaper", the override of a theme or accent) is kept
 * per account. Upstream stores it in "themeconfig" under "&lt;theme&gt;[_&lt;accent&gt;]_owp"; account slot 0 keeps
 * that key and slot N uses "..._owp_aN" (the same convention as upstream's per-account "2remoteThemesHash" keys).
 * Accounts may share a picture file (the migration copies only the settings), so a picture is deleted only when
 * no override of any account still names it. Theme.java holds the in-memory switch.
 */
public final class OwpengramWallpapers {

    private static final String MIGRATED_KEY = "owpengram_wallpaper_per_account";
    private static final Pattern OVERRIDE_KEY = Pattern.compile("^.+_owp(_a\\d+)?$");
    private static final Pattern ACCOUNT_KEY = Pattern.compile("^.+_owp_a\\d+$");

    private OwpengramWallpapers() {
    }

    /** Suffix of an account's override keys; slot 0 keeps upstream's unsuffixed keys. */
    public static String keySuffix(int account) {
        return account <= 0 ? "" : "_a" + account;
    }

    /** The selected account, also before UserConfig is loaded (Theme is initialised early). */
    public static int selectedAccount() {
        try {
            final UserConfig config = UserConfig.getInstance(0);
            final int account = config.isConfigLoaded() ? UserConfig.selectedAccount : config.getPreferences().getInt("selectedAccount", 0);
            return account >= 0 && account < UserConfig.MAX_ACCOUNT_COUNT ? account : 0;
        } catch (Throwable e) {
            FileLog.e(e);
            return 0;
        }
    }

    private static boolean hasUser(int account) {
        return UserConfig.getInstance(account).getPreferences().contains("user");
    }

    /**
     * Once: every account signed in now inherits the app-wide overrides (unsuffixed keys). When slot 0 is not
     * signed in, its keys are dropped, so the next account added there starts from the default.
     */
    public static void migrate(SharedPreferences themeConfig) {
        try {
            if (themeConfig.getBoolean(MIGRATED_KEY, false)) {
                return;
            }
            final SharedPreferences.Editor editor = themeConfig.edit();
            final ArrayList<Integer> accounts = new ArrayList<>();
            for (int a = 1; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
                if (hasUser(a)) {
                    accounts.add(a);
                }
            }
            final boolean keepFirst = hasUser(0);
            final ArrayList<String> pictures = new ArrayList<>();
            for (Map.Entry<String, ?> entry : themeConfig.getAll().entrySet()) {
                final String key = entry.getKey();
                if (!(entry.getValue() instanceof String) || !key.endsWith("_owp")) {
                    continue;
                }
                for (int a : accounts) {
                    editor.putString(key + keySuffix(a), (String) entry.getValue());
                }
                if (!keepFirst) {
                    editor.remove(key);
                    addPictures((String) entry.getValue(), pictures);
                }
            }
            editor.putBoolean(MIGRATED_KEY, true).commit();
            for (String name : pictures) {
                deletePictureIfUnused(themeConfig, name);
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    private static void addPictures(String json, ArrayList<String> out) {
        try {
            final JSONObject object = new JSONObject(json);
            out.add(object.optString("wall"));
            out.add(object.optString("owall"));
        } catch (Throwable ignore) {

        }
    }

    private static boolean isAccountKey(String key, int account) {
        if (account <= 0) {
            return key.endsWith("_owp") && OVERRIDE_KEY.matcher(key).matches();
        }
        return key.endsWith("_owp" + keySuffix(account)) && ACCOUNT_KEY.matcher(key).matches();
    }

    /** On logout: removes the account's overrides and the pictures no other account uses. */
    public static void clearAccount(SharedPreferences themeConfig, int account) {
        try {
            final SharedPreferences.Editor editor = themeConfig.edit();
            final ArrayList<String> pictures = new ArrayList<>();
            for (Map.Entry<String, ?> entry : themeConfig.getAll().entrySet()) {
                final String key = entry.getKey();
                if (!(entry.getValue() instanceof String) || !isAccountKey(key, account)) {
                    continue;
                }
                editor.remove(key);
                addPictures((String) entry.getValue(), pictures);
            }
            editor.commit();
            for (String name : pictures) {
                deletePictureIfUnused(themeConfig, name);
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    /** Deletes a user wallpaper picture unless an override of any account still names it. */
    public static void deletePictureIfUnused(SharedPreferences themeConfig, String name) {
        if (TextUtils.isEmpty(name)) {
            return;
        }
        final String quoted = JSONObject.quote(name);
        for (Map.Entry<String, ?> entry : themeConfig.getAll().entrySet()) {
            final Object value = entry.getValue();
            if (value instanceof String && ((String) value).contains(quoted) && OVERRIDE_KEY.matcher(entry.getKey()).matches()) {
                return;
            }
        }
        WallpaperFiles.userPicture(name).delete();
    }
}
