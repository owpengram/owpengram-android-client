package org.telegram.owpengram;

import android.text.TextUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;

/**
 * Texts for the email identity of an OwpenGram server (release/EMAIL_IDENTITY_CONTRACT.md). On an email server the
 * account's number is only a stand-in, and sharing "my contact" gives the other side the email: every place that
 * shares it asks first, naming the email. The checks themselves live in MessagesController
 * (owpengramIdentityKind, owpengramHidesPhones, isOwpengramStandInPhone).
 */
public final class OwpengramIdentity {

    private OwpengramIdentity() {
    }

    /** The account's own login email (app config owpengram_account_email), "" while it's unknown. */
    public static String ownEmail(int account) {
        final String email = MessagesController.getInstance(account).owpengramAccountEmail;
        return email == null ? "" : email;
    }

    /** "Share your email x with peer?", the email and the peer in bold; without the email while it's unknown. */
    public static CharSequence shareEmailText(int account, String peerName) {
        final String email = ownEmail(account);
        final String peer = peerName == null ? "" : peerName;
        final String text = TextUtils.isEmpty(email)
                ? LocaleController.formatString(R.string.OwpgShareEmailTextNoEmail, peer)
                : LocaleController.formatString(R.string.OwpgShareEmailText, email, peer);
        return AndroidUtilities.replaceTags(text);
    }
}
