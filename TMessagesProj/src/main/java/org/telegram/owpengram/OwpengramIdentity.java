package org.telegram.owpengram;

import android.text.TextUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;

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

    /**
     * v2: a contact share (attach > Contact, the phonebook share sheet) of another person on an email server carries
     * their email as a vCard EMAIL item, as a phone share carries TEL (the message goes out with phone_number ""). Adds
     * it to items unless an item with the same value is there. The own account is shared through the "Share your email"
     * confirmation instead, so it is skipped. Returns whether the user has an email to share.
     */
    public static boolean addEmailVcardItem(int account, TLRPC.User user, ArrayList<AndroidUtilities.VcardItem> items) {
        if (user == null || UserObject.isUserSelf(user)) {
            return false;
        }
        final String email = MessagesController.getInstance(account).owpengramUserEmail(user);
        if (TextUtils.isEmpty(email)) {
            return false;
        }
        for (int a = 0; a < items.size(); a++) {
            final AndroidUtilities.VcardItem item = items.get(a);
            if (item.type == 1 && email.equalsIgnoreCase(item.getValue(false))) {
                return true;
            }
        }
        final AndroidUtilities.VcardItem item = new AndroidUtilities.VcardItem();
        item.type = 1;
        item.vcardData.add(item.fullData = "EMAIL:" + email);
        items.add(0, item);
        return true;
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
