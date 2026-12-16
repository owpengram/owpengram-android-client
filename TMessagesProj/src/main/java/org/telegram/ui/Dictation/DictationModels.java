// [DICTATION] The on-device speech models' files, from the server (messages.getTranscriptionModels, layer 234): one
// Document per tinyasr line (by its languages: these make DictationAsr's models and languages), tinylid ("tinylid"), the Silero VAD ("silero-vad")
// and tinypar ("tinypar", tinyasr 8: the paragraphs of long transcriptions), each gzipped.
// The list is asked for the speech library's version (tinyasr_version) once a day, after an app update, and from the speech settings,
// and kept (with each entry's Document) for offline use. A Document downloads through FileLoader into the cache, is
// unzipped into its place and the cache copy dropped; the Document's id is remembered with the file. A newer Document for
// a file that's there downloads only on Wi-Fi with auto-download on, the old file serving until it replaces it. No list
// (an empty one, or the method failing): no on-device speech features at all (see hasModels).
// OwpenGram: one list per server (OwpengramServers.serverScopeKeyForAccount; Telegram's is "" and keeps the original
// prefs keys), asked, downloaded and its file references refreshed only through an account of that server. A file
// remembers which server's list installed it: only that server updates it; any other server's accounts use it as it is.
package org.telegram.ui.Dictation;

import android.content.SharedPreferences;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Base64;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.DownloadController;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.owpengram.OwpengramServers;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.SerializedData;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.Vector;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

final class DictationModels {

    static final String LID = "tinylid";
    static final String VAD = "silero-vad";
    static final String PAR = "tinypar";
    private static final long CHECK_PERIOD = 24 * 60 * 60 * 1000L;
    private static final long EMPTY_CHECK_PERIOD = 60 * 60 * 1000L; // none for this app yet: they may come any time
    private static final long MIN_FETCH_PERIOD = 60 * 1000L; // the method's flood limit: 20 a minute
    private static final long FETCH_WAIT_MS = 20000;
    private static final long STALL_MS = 120000;
    private static final long INSTALLED_CHECK_MS = 10000; // OwpenGram: the installed models' servers, looked at again after this
    private static final String PREFS_LIST = "speech_models", PREFS_CHECKED = "speech_models_checked",
        PREFS_BUILD = "speech_models_build", PREFS_DOC = "speech_doc_";
    // OwpenGram: the server whose list installed a file (none: Telegram's, or from before servers were told apart); under
    // PREFS_DOC, so forgetAll drops it too. PREFS_SCOPED: the one-time check of the list kept before lists were per server
    private static final String PREFS_DOC_SERVER = "speech_doc_server_", PREFS_SCOPED = "speech_models_scoped";

    public interface Progress {
        /** On the downloading thread: {@code read} of {@code total} (gzipped) bytes. */
        void on(long read, long total);
    }

    /** OwpenGram: one server's list and its fetching (upstream keeps these once, for the one list). */
    private static final class Server {
        final String scope;
        ArrayList<TLRPC.TL_transcriptionModel> list; // null: never fetched
        long lastFetch;
        long lastDueCheck;
        CountDownLatch fetching;

        Server(String scope) {
            this.scope = scope;
        }
    }

    private static final HashMap<String, Server> servers = new HashMap<>();
    private static boolean migrated;
    private static String[] installedBy; // OwpenGram: the servers that installed the model files there (see installedScopes)
    private static long installedAt;

    private DictationModels() {}

    private static SharedPreferences prefs() {
        return MessagesController.getGlobalMainSettings();
    }

    // ---------------------------------------------------------------- servers (OwpenGram)

    /** OwpenGram: {@code account}'s server ("" for Telegram): the list its speech features go by. */
    static String scope(int account) {
        return OwpengramServers.serverScopeKeyForAccount(account);
    }

    /** OwpenGram: the selected account's server: the list DictationAsr's models, downloads and settings go by. */
    static String currentScope() {
        return scope(UserConfig.selectedAccount);
    }

    private static synchronized Server server(String scope) {
        Server s = servers.get(scope);
        if (s == null) servers.put(scope, s = new Server(scope));
        return s;
    }

    /** OwpenGram: a prefs key of {@code scope}'s list; Telegram's keeps the original one. */
    private static String key(String base, String scope) {
        return TextUtils.isEmpty(scope) ? base : base + "@" + scope;
    }

    private static boolean isServerAccount(int account, String scope) {
        return UserConfig.isValidAccount(account) // activated
            && !ConnectionsManager.getInstance(account).isTestBackend() && scope.equals(scope(account));
    }

    /**
     * OwpenGram: the account {@code scope}'s list is asked and its files downloaded with: a production one of that server
     * (a test server's has no models) — the selected one, else {@code asking}, else any. Upstream: any production account
     * (the list being the same for all). -1: none on that server.
     */
    private static int accountFor(String scope, int asking) {
        final int selected = UserConfig.selectedAccount;
        if (isServerAccount(selected, scope)) return selected;
        if (isServerAccount(asking, scope)) return asking;
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            if (isServerAccount(a, scope)) return a;
        }
        // none activated in production: the selected one, as upstream's getProductionAccount — if it is on that server
        return UserConfig.isValidAccount(selected) && scope.equals(scope(selected)) ? selected : -1;
    }

    /** OwpenGram: the server whose list {@code m} is from (it, or else its Document); null: no list known has it. */
    private static synchronized String scopeOf(TLRPC.TL_transcriptionModel m) {
        if (m == null) return null;
        for (Server s : servers.values()) {
            if (s.list == null) continue;
            for (TLRPC.TL_transcriptionModel e : s.list) {
                if (e == m) return s.scope;
            }
        }
        final Server current = servers.get(currentScope());
        if (current != null && hasDocument(current.list, m.document.id)) return current.scope;
        for (Server s : servers.values()) {
            if (hasDocument(s.list, m.document.id)) return s.scope;
        }
        return null;
    }

    private static boolean hasDocument(ArrayList<TLRPC.TL_transcriptionModel> l, long id) {
        if (l == null) return false;
        for (TLRPC.TL_transcriptionModel e : l) {
            if (e.document.id == id) return true;
        }
        return false;
    }

    /** OwpenGram: the server whose list installed {@code f} ("": Telegram's, or not known). */
    private static String installer(File f) {
        final String s = prefs().getString(PREFS_DOC_SERVER + f.getName(), null);
        return s != null ? s : "";
    }

    /** OwpenGram: the servers that installed the model (.tzf) files there, looked at at most every few seconds. */
    private static synchronized String[] installedScopes() {
        final long now = SystemClock.elapsedRealtime();
        if (installedBy == null || now - installedAt > INSTALLED_CHECK_MS) {
            installedAt = now;
            final ArrayList<String> out = new ArrayList<>();
            final File[] files = DictationAsr.dir().listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.getName().endsWith(".tzf")) out.add(installer(f));
                }
            }
            installedBy = out.toArray(new String[0]);
        }
        return installedBy;
    }

    private static synchronized void installedChanged() {
        installedBy = null;
    }

    /**
     * OwpenGram: lists were one before, written by whichever account asked (an OwpenGram server answers an empty list): an
     * empty one kept then is dropped (Telegram's is asked again at once, as upstream does with an empty one); a non-empty
     * one only Telegram gives, so it stays Telegram's (same keys). Were it another server's, its downloads would fail
     * through Telegram and the list be asked for again.
     */
    private static synchronized void migrate() {
        if (migrated) return;
        migrated = true;
        if (prefs().getBoolean(PREFS_SCOPED, false)) return;
        final SharedPreferences.Editor e = prefs().edit().putBoolean(PREFS_SCOPED, true);
        final String s = prefs().getString(PREFS_LIST, null);
        if (s != null) {
            final ArrayList<TLRPC.TL_transcriptionModel> l = parse(s);
            if (l == null || l.isEmpty()) e.remove(PREFS_LIST).remove(PREFS_CHECKED).remove(PREFS_BUILD);
        }
        e.apply();
    }

    // ---------------------------------------------------------------- the list

    private static ArrayList<TLRPC.TL_transcriptionModel> parse(String s) {
        try {
            final SerializedData data = new SerializedData(Base64.decode(s, Base64.DEFAULT));
            final int n = data.readInt32(true);
            final ArrayList<TLRPC.TL_transcriptionModel> l = new ArrayList<>(n);
            for (int i = 0; i < n; i++) l.add(TLRPC.TL_transcriptionModel.TLdeserialize(data, data.readInt32(true), true));
            data.cleanup();
            return l;
        } catch (Throwable e) {
            FileLog.e("Dictation: speech models: cached list unreadable", e);
            return null;
        }
    }

    private static synchronized ArrayList<TLRPC.TL_transcriptionModel> cached(Server server) {
        if (server.list == null) {
            migrate();
            final String s = prefs().getString(key(PREFS_LIST, server.scope), null);
            if (s == null) return null;
            final ArrayList<TLRPC.TL_transcriptionModel> l = parse(s);
            if (l != null) {
                server.list = l;
            } else {
                prefs().edit().remove(key(PREFS_LIST, server.scope)).apply();
            }
        }
        return server.list;
    }

    private static void store(String scope, ArrayList<TLRPC.TL_transcriptionModel> l) {
        final SerializedData data = new SerializedData();
        data.writeInt32(l.size());
        for (TLRPC.TL_transcriptionModel m : l) m.serializeToStream(data);
        prefs().edit()
            .putString(key(PREFS_LIST, scope), Base64.encodeToString(data.toByteArray(), Base64.NO_WRAP))
            .putLong(key(PREFS_CHECKED, scope), System.currentTimeMillis())
            .putString(key(PREFS_BUILD, scope), BuildVars.BUILD_VERSION_STRING + "/" + DictationAsr.version())
            .apply();
        data.cleanup();
    }

    /**
     * The server has speech models for this app (a tinyasr line in its list): the on-device speech features (dictation,
     * the live transcript of voice recordings, call captions, local transcription of voice messages, the speech
     * settings) exist only then. Not known yet: no, while the list is asked for.
     * OwpenGram: {@code account}'s server's list; or a model file another server's list installed (used as it is).
     */
    static boolean hasModels(int account) {
        final Server server = server(scope(account));
        final long now = SystemClock.elapsedRealtime();
        if (server.lastDueCheck == 0 || now - server.lastDueCheck > MIN_FETCH_PERIOD) { // asked while things draw: the prefs once a minute
            server.lastDueCheck = now;
            if (due(server)) fetch(server, account);
        }
        final ArrayList<TLRPC.TL_transcriptionModel> l = cached(server);
        if (l != null) {
            for (TLRPC.TL_transcriptionModel m : l) {
                if (isModel(m)) return true;
            }
        }
        // OwpenGram: files of this server's own list go by it (its empty list: none, as upstream); another server's serve
        for (String by : installedScopes()) {
            if (!by.equals(server.scope)) return true;
        }
        return false;
    }

    /** A tinyasr line's entry (not tinylid's, the VAD's or tinypar's). */
    static boolean isModel(TLRPC.TL_transcriptionModel m) {
        return !m.languages.isEmpty() && !m.languages.contains(LID) && !m.languages.contains(VAD) && !m.languages.contains(PAR);
    }

    /** The list known so far (null: never fetched). OwpenGram: the selected account's server's. */
    static ArrayList<TLRPC.TL_transcriptionModel> cachedList() {
        return cachedList(currentScope());
    }

    /** OwpenGram: {@code scope}'s list known so far (null: never fetched). */
    static ArrayList<TLRPC.TL_transcriptionModel> cachedList(String scope) {
        return cached(server(scope));
    }

    /** The list's last fetch is a day old (an empty one: an hour, or not this launch), from an older app, or there's none. */
    private static boolean due(Server server) {
        final ArrayList<TLRPC.TL_transcriptionModel> l = cached(server);
        final long age = System.currentTimeMillis() - prefs().getLong(key(PREFS_CHECKED, server.scope), 0);
        return l == null
            || age > (l.isEmpty() ? EMPTY_CHECK_PERIOD : CHECK_PERIOD)
            || l.isEmpty() && server.lastFetch == 0
            || !(BuildVars.BUILD_VERSION_STRING + "/" + DictationAsr.version()).equals(prefs().getString(key(PREFS_BUILD, server.scope), null));
    }

    /** From the speech settings: asks for the list again (not more than once a minute), in the background.
     *  OwpenGram: the selected account's server's. */
    static void refresh() {
        refresh(UserConfig.selectedAccount);
    }

    /** OwpenGram: {@link #refresh()} of {@code account}'s server's list. */
    static void refresh(int account) {
        final CountDownLatch l = fetch(server(scope(account)), account);
        if (l != null) new Thread(() -> await(l), "DictationModels").start();
    }

    /** On a background thread: the list, fetched first if it's {@link #due} (waiting for it a while).
     *  OwpenGram: the selected account's server's. */
    static ArrayList<TLRPC.TL_transcriptionModel> list() {
        final int account = UserConfig.selectedAccount;
        final Server server = server(scope(account));
        if (due(server)) {
            final CountDownLatch l = fetch(server, account);
            if (l != null) await(l);
        }
        return cached(server);
    }

    /** On a background thread: the list asked for again now (not more than once a minute: then the one known so far),
     *  whatever its age — tinylid's own update check. OwpenGram: the selected account's server's. */
    static ArrayList<TLRPC.TL_transcriptionModel> fresh() {
        final int account = UserConfig.selectedAccount;
        final Server server = server(scope(account));
        final CountDownLatch l = fetch(server, account);
        if (l != null) await(l);
        return cached(server);
    }

    private static void await(CountDownLatch l) {
        try {
            l.await(FETCH_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignore) {}
    }

    /** Sends messages.getTranscriptionModels (or joins the one on its way); null: one was sent too recently.
     *  OwpenGram: {@code server}'s, through an account of it ({@link #accountFor}); null: none. */
    private static synchronized CountDownLatch fetch(Server server, int asking) {
        if (server.fetching != null) return server.fetching;
        final long now = SystemClock.elapsedRealtime();
        if (server.lastFetch != 0 && now - server.lastFetch < MIN_FETCH_PERIOD) return null;
        final int account = accountFor(server.scope, asking);
        if (!UserConfig.isValidAccount(account)) return null;
        server.lastFetch = now;
        final CountDownLatch latch = server.fetching = new CountDownLatch(1);
        final TLRPC.TL_messages_getTranscriptionModels req = new TLRPC.TL_messages_getTranscriptionModels();
        req.version = DictationAsr.version(); // the server gives no model newer than the library compiled in
        ConnectionsManager.getInstance(account).sendRequest(req, (res, err) -> {
            if (res instanceof Vector && !server.scope.equals(scope(account))) {
                // OwpenGram: the account went to another server meanwhile (logged out, the slot reused): not this list
                FileLog.d("Dictation: speech models: account " + account + " left the server, list ignored");
            } else if (res instanceof Vector) {
                final ArrayList<TLRPC.TL_transcriptionModel> l = new ArrayList<>();
                for (Object o : ((Vector<?>) res).objects) {
                    if (o instanceof TLRPC.TL_transcriptionModel && ((TLRPC.TL_transcriptionModel) o).document instanceof TLRPC.TL_document) {
                        l.add((TLRPC.TL_transcriptionModel) o);
                    }
                }
                synchronized (DictationModels.class) {
                    server.list = l;
                    store(server.scope, l);
                }
                FileLog.d("Dictation: speech models: " + l.size() + " from the server" + (server.scope.isEmpty() ? "" : " " + server.scope));
                DictationAsr.rebuildModels();
                DictationAsr.notifyChanged();
            } else {
                FileLog.d("Dictation: speech models: list failed: " + (err != null ? err.text : null));
            }
            synchronized (DictationModels.class) {
                server.fetching = null;
            }
            latch.countDown();
        });
        return latch;
    }

    /** The list's entry with exactly {@code langs} (a tinyasr line's, or {@link #LID} / {@link #VAD} / {@link #PAR}); null: none. */
    static TLRPC.TL_transcriptionModel find(ArrayList<TLRPC.TL_transcriptionModel> l, String... langs) {
        if (l == null) return null;
        final String[] want = langs.clone();
        Arrays.sort(want);
        for (TLRPC.TL_transcriptionModel m : l) {
            final String[] have = m.languages.toArray(new String[0]);
            Arrays.sort(have);
            if (Arrays.equals(want, have)) return m;
        }
        return null;
    }

    /** The (gzipped) size of the entry with {@code langs} in the list known so far, or 0. OwpenGram: the selected account's server's. */
    static long size(String... langs) {
        final TLRPC.TL_transcriptionModel m = find(cachedList(), langs);
        return m != null ? m.document.size : 0;
    }

    // ---------------------------------------------------------------- files

    static void forget(File f) {
        prefs().edit().remove(PREFS_DOC + f.getName()).remove(PREFS_DOC_SERVER + f.getName()).apply(); // OwpenGram: its server too
        installedChanged();
    }

    /** All the files' Document ids (after their files were deleted). OwpenGram: and the servers that installed them. */
    static void forgetAll() {
        final SharedPreferences.Editor e = prefs().edit();
        for (String key : prefs().getAll().keySet()) {
            if (key.startsWith(PREFS_DOC)) e.remove(key);
        }
        e.apply();
        installedChanged();
    }

    /** user 11-14: the auto-download preset of the network now (Wi-Fi / mobile / roaming) is on — a missing model, the
     *  VAD or tinylid may download by itself; off: only what the user asks for (the settings, a language picked)
     *  OwpenGram: the preset of the account the selected account's server's files download with. */
    public static boolean canAutoDownload() {
        int account = accountFor(currentScope(), UserConfig.selectedAccount);
        if (account < 0) account = UserConfig.selectedAccount;
        final DownloadController dc = DownloadController.getInstance(account);
        final int type = ApplicationLoader.getAutodownloadNetworkType();
        final DownloadController.Preset p = type == org.telegram.messenger.StatsController.TYPE_WIFI ? dc.getCurrentWiFiPreset()
            : type == org.telegram.messenger.StatsController.TYPE_ROAMING ? dc.getCurrentRoamingPreset() : dc.getCurrentMobilePreset();
        return p != null && p.enabled;
    }

    /** A newer Document for a file that's there replaces it in the background: on Wi-Fi, with auto-download on.
     *  OwpenGram: the preset of the account {@code scope}'s files download with. */
    private static boolean canUpdate(String scope) {
        final int account = accountFor(scope, UserConfig.selectedAccount);
        return account >= 0 && ApplicationLoader.isConnectedToWiFi() && DownloadController.getInstance(account).getCurrentWiFiPreset().enabled;
    }

    /** {@code f} is there but from another Document than {@code m}'s: an update the background download skips off Wi-Fi /
     *  auto-download (the speech settings offer it). OwpenGram: only from the server whose list installed it. */
    static boolean hasUpdate(TLRPC.TL_transcriptionModel m, File f) {
        if (m == null || !f.exists()) return false;
        final String scope = scopeOf(m);
        if (scope == null || !scope.equals(installer(f))) return false; // OwpenGram: another server's file: used as it is
        return prefs().getLong(PREFS_DOC + f.getName(), 0) != m.document.id;
    }

    static int download(TLRPC.TL_transcriptionModel m, File f, Progress progress) {
        return download(m, f, false, progress);
    }

    /**
     * On a background thread: has {@code m}'s file at {@code f} — downloaded and unzipped if it's missing, or replaced if
     * it's from another Document (see {@link #canUpdate}; {@code update}: asked for from the settings, on any network).
     * OwpenGram: through an account of the server whose list {@code m} is from; a file another server's list installed is
     * used as it is, never replaced through this one.
     * @return 1 downloaded, 0 there already, -1 failed.
     */
    static int download(TLRPC.TL_transcriptionModel m, File f, boolean update, Progress progress) {
        if (m == null) return f.exists() ? 0 : -1;
        final String scope = scopeOf(m);
        if (scope == null) return f.exists() ? 0 : -1; // OwpenGram: no list known has it (any more)
        final TLRPC.Document doc = m.document;
        final String key = PREFS_DOC + f.getName();
        if (f.exists()) {
            if (prefs().getLong(key, 0) == doc.id) return 0;
            if (!scope.equals(installer(f))) return 0; // OwpenGram: another server's file
            if (!update && !canUpdate(scope)) {
                FileLog.d("Dictation: speech models: " + f.getName() + " has an update, not on Wi-Fi / auto-download");
                return 0;
            }
        }
        final int account = accountFor(scope, UserConfig.selectedAccount);
        if (account < 0) { // OwpenGram: no account of that server left to download through
            FileLog.d("Dictation: speech models: no account on " + scope + " for " + f.getName());
            return f.exists() ? 0 : -1;
        }
        final long t0 = SystemClock.elapsedRealtime();
        final File gz = load(doc, account, scope, progress);
        if (gz == null) return -1;
        final File tmp = new File(f.getParentFile(), f.getName() + ".part");
        try {
            f.getParentFile().mkdirs();
            try (InputStream raw = new BufferedInputStream(new FileInputStream(gz)); OutputStream out = new FileOutputStream(tmp)) {
                raw.mark(2);
                final boolean gzipped = raw.read() == 0x1f && raw.read() == 0x8b;
                raw.reset();
                final InputStream in = gzipped ? new GZIPInputStream(raw, 1 << 16) : raw;
                final byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            if (!tmp.renameTo(f)) {
                FileLog.d("Dictation: speech models: couldn't store " + f.getName());
                return -1;
            }
            final SharedPreferences.Editor ed = prefs().edit().putLong(key, doc.id);
            // OwpenGram: the server that installed it (Telegram's: no key, as before)
            if (scope.isEmpty()) {
                ed.remove(PREFS_DOC_SERVER + f.getName());
            } else {
                ed.putString(PREFS_DOC_SERVER + f.getName(), scope);
            }
            ed.apply();
            installedChanged();
            FileLog.d("Dictation: speech models: " + f.getName() + " (" + TextUtils.join(",", m.languages) + " v" + m.version + "), "
                + gz.length() + " → " + f.length() + " bytes in " + (SystemClock.elapsedRealtime() - t0) + " ms");
            return 1;
        } catch (Throwable e) {
            FileLog.e("Dictation: speech models: " + f.getName() + " unzip failed", e);
            return -1;
        } finally {
            tmp.delete();
            gz.delete();
        }
    }

    /** On a background thread: downloads {@code doc} through FileLoader into the cache; its file, or null.
     *  OwpenGram: with {@code account} (of {@code scope}, whose list has it: its file reference is refreshed there too). */
    private static File load(TLRPC.Document doc, int account, String scope, Progress progress) {
        final FileLoader loader = FileLoader.getInstance(account);
        final File path = loader.getPathToAttach(doc, true);
        if (path.exists()) return path;
        final String name = FileLoader.getAttachFileName(doc);
        final CountDownLatch done = new CountDownLatch(1);
        final File[] result = new File[1];
        final long[] lastEvent = {SystemClock.elapsedRealtime()};
        final NotificationCenter.NotificationCenterDelegate observer = new NotificationCenter.NotificationCenterDelegate() {
            @Override
            public void didReceivedNotification(int id, int acc, Object... args) {
                if (args.length == 0 || !name.equals(args[0])) return;
                lastEvent[0] = SystemClock.elapsedRealtime();
                if (id == NotificationCenter.fileLoadProgressChanged) {
                    if (progress != null) progress.on((Long) args[1], (Long) args[2]);
                    return;
                }
                if (id == NotificationCenter.fileLoaded) {
                    result[0] = args.length > 1 && args[1] instanceof File ? (File) args[1] : path;
                } else if (id == NotificationCenter.fileLoadFailed) {
                    FileLog.d("Dictation: speech models: " + name + " download failed (" + (args.length > 1 ? args[1] : "") + ")");
                    // a stale file reference among other things: the list is asked for again next time
                    prefs().edit().remove(key(PREFS_CHECKED, scope)).apply();
                } else {
                    return;
                }
                done.countDown();
            }
        };
        final int[] events = {NotificationCenter.fileLoadProgressChanged, NotificationCenter.fileLoaded, NotificationCenter.fileLoadFailed};
        AndroidUtilities.runOnUIThread(() -> {
            final NotificationCenter nc = NotificationCenter.getInstance(account);
            for (int e : events) nc.addObserver(observer, e);
            loader.loadFile(doc, "speech_model", FileLoader.PRIORITY_HIGH, 1);
        });
        try {
            // no word from FileLoader for this long: given up on (the next recording tries again)
            while (!done.await(10, TimeUnit.SECONDS)) {
                if (SystemClock.elapsedRealtime() - lastEvent[0] > STALL_MS) {
                    FileLog.d("Dictation: speech models: " + name + " download stalled");
                    break;
                }
            }
        } catch (InterruptedException ignore) {
        } finally {
            AndroidUtilities.runOnUIThread(() -> {
                final NotificationCenter nc = NotificationCenter.getInstance(account);
                for (int e : events) nc.removeObserver(observer, e);
            });
        }
        return result[0] != null && result[0].exists() ? result[0] : null;
    }
}
