package org.telegram.owpengram;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;

/**
 * The chat list's collapsed-stories header shows a "Telegram" wordmark image upstream (R.drawable.telegram_logo_2).
 * This draws the same title the chat list's action bar shows instead: the account's server name, else the app name.
 * White text, so the stock MULTIPLY colour filter of the logo view tints it like the wordmark.
 */
public class OwpengramTitleDrawable extends Drawable {

    private final String text;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect bounds = new Rect();
    private final int height;

    public OwpengramTitleDrawable(int account, int heightPx) {
        final String serverName = OwpengramServers.serverNameForAccount(account);
        text = serverName != null ? serverName : LocaleController.getString(R.string.AppName);
        paint.setColor(Color.WHITE);
        paint.setTypeface(AndroidUtilities.bold());
        paint.setTextSize(AndroidUtilities.dp(20));
        height = heightPx;
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        final Rect b = getBounds();
        paint.getTextBounds(text, 0, text.length(), bounds);
        // glyphs centred vertically in the view (the wordmark had no descender)
        final float y = b.top + (b.height() - bounds.height()) / 2f - bounds.top;
        canvas.drawText(text, b.left, y, paint);
    }

    @Override
    public int getIntrinsicWidth() {
        return (int) Math.ceil(paint.measureText(text));
    }

    @Override
    public int getIntrinsicHeight() {
        return height;
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
