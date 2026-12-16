package org.telegram.owpengram;

import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.text.SpannableString;
import android.text.Spanned;

import androidx.core.content.ContextCompat;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.ui.Components.ColoredImageSpan;

/**
 * OwpenGram anonymous numbers: "+0" followed by 8 digits (user.phone
 * "063012004"). help.getCountriesList lists them as the virtual country
 * iso2 "XO", default_name "Anonymous Numbers", country code "0" -- our
 * counterpart of Telegram's "FT" (+888 Fragment). Unlike FT, they are not
 * collectibles: no Fragment / "buy number" actions.
 *
 * Regional indicators "X O" are not a real flag, so wherever a country flag
 * is drawn, XO gets our own flag image (R.drawable.flag_anonymous_numbers).
 *
 * Unrelated to EmailSignupPhone's "888" wire encoding.
 */
public final class AnonymousNumbers {

    public static final String ISO2 = "XO";
    public static final String COUNTRY_CODE = "0";
    public static final String DEFAULT_NAME = "Anonymous Numbers";

    /** Text getLanguageFlag returns for XO where no image can be drawn: the white flag emoji. */
    public static final String FALLBACK_FLAG = "\uD83C\uDFF3";

    private AnonymousNumbers() {
    }

    public static boolean isCountry(String iso2) {
        return ISO2.equalsIgnoreCase(iso2);
    }

    /** True for a +0 anonymous number (with or without '+', spaces). Real country codes never start with 0. */
    public static boolean isPhone(String phone) {
        if (phone == null) {
            return false;
        }
        for (int i = 0; i < phone.length(); i++) {
            char c = phone.charAt(i);
            if (c >= '0' && c <= '9') {
                return c == '0';
            }
        }
        return false;
    }

    /**
     * "+0 6301 2004" for a +0 number with 8 digits after the 0 (the server's
     * "XXXX XXXX" pattern); null for anything else. stripped: digits and an
     * optional leading '+', as PhoneFormat.strip leaves them.
     */
    public static String format(String stripped) {
        if (stripped == null) {
            return null;
        }
        String digits = stripped.startsWith("+") ? stripped.substring(1) : stripped;
        if (digits.length() != 9 || digits.charAt(0) != '0') {
            return null;
        }
        for (int i = 1; i < digits.length(); i++) {
            char c = digits.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        return "+0 " + digits.substring(1, 5) + " " + digits.substring(5);
    }

    /** The name shown for XO: the server's default_name, else "Anonymous Numbers" (never a locale lookup). */
    public static String name(String serverDefaultName) {
        return serverDefaultName == null || serverDefaultName.isEmpty() ? DEFAULT_NAME : serverDefaultName;
    }

    public static Drawable flagDrawable() {
        Drawable d = ContextCompat.getDrawable(ApplicationLoader.applicationContext, R.drawable.flag_anonymous_numbers);
        return d == null ? null : d.mutate();
    }

    /**
     * The flag to put into text for a country: for XO a one-character span
     * drawing our flag image, emoji-sized for fontMetrics (call before
     * Emoji.replaceEmoji, which leaves ColoredImageSpan ranges alone);
     * otherwise flag unchanged.
     */
    public static CharSequence flagText(String iso2, CharSequence flag, Paint.FontMetricsInt fontMetrics) {
        if (!isCountry(iso2)) {
            return flag;
        }
        Drawable drawable = flagDrawable();
        if (drawable == null) {
            return flag;
        }
        ColoredImageSpan span = new ColoredImageSpan(drawable, ColoredImageSpan.ALIGN_CENTER);
        span.recolorDrawable = false;
        int size = fontMetrics == null ? 0 : Math.abs(fontMetrics.ascent) + Math.abs(fontMetrics.descent);
        if (size > 0) {
            span.setRelativeSize(fontMetrics);
        } else {
            span.setSize(AndroidUtilities.dp(20));
        }
        SpannableString s = new SpannableString("\uFFFC");
        s.setSpan(span, 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }
}
