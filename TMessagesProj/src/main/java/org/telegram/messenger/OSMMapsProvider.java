/*
 * This is the source code of OwpenGram for Android, a fork of Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 */

package org.telegram.messenger;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;

import androidx.core.content.ContextCompat;
import androidx.core.util.Consumer;

import org.osmdroid.config.Configuration;
import org.osmdroid.config.IConfigurationProvider;
import org.osmdroid.events.MapListener;
import org.osmdroid.events.ScrollEvent;
import org.osmdroid.events.ZoomEvent;
import org.osmdroid.tileprovider.MapTileProviderBase;
import org.osmdroid.tileprovider.MapTileProviderBasic;
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase;
import org.osmdroid.tileprovider.tilesource.TileSourcePolicy;
import org.osmdroid.util.BoundingBox;
import org.osmdroid.util.GeoPoint;
import org.osmdroid.util.MapTileIndex;
import org.osmdroid.views.CustomZoomButtonsController;
import org.osmdroid.views.MapView;
import org.osmdroid.views.Projection;
import org.osmdroid.views.overlay.Marker;
import org.osmdroid.views.overlay.Overlay;
import org.osmdroid.views.overlay.Polygon;
import org.osmdroid.views.overlay.TilesOverlay;
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider;
import org.osmdroid.views.overlay.mylocation.IMyLocationProvider;
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay;
import org.telegram.messenger.browser.Browser;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * OwpenGram: the in-app map on osmdroid (OpenStreetMap raster tiles) instead of the Google Maps SDK. The Google Maps
 * key in the manifest is Telegram's and only works for Telegram's own package and signature, so its map stayed blank.
 * <p>
 * Tiles are per account: the account's server can name its own tile URL in the app config
 * ({@code owpengram_map_tile_url}, {@code https://host/maptiles/{z}/{x}/{y}.png}) with its attribution
 * ({@code owpengram_map_attribution}). Without them (Telegram accounts too) the public OSM tiles are used, with the
 * User-Agent the OSM tile policy asks for. "© OpenStreetMap contributors" is always drawn on the map.
 */
public class OSMMapsProvider implements IMapsProvider {

    public static final String OSM_TILE_URL = "https://tile.openstreetmap.org/{z}/{x}/{y}.png";
    public static final String OSM_ATTRIBUTION = "© OpenStreetMap contributors";
    public static final String OSM_COPYRIGHT_URL = "https://www.openstreetmap.org/copyright";

    private static final int TILE_MIN_ZOOM = 0;
    private static final int TILE_MAX_ZOOM = 19;
    private static final double VIEW_MIN_ZOOM = 2;
    /**
     * Telegram's screens pick their zooms against Google's range (a place: max - 4, a venue: max - 9, the world: min + 4).
     * Google's max is 21, the tiles stop at 19: the max is reported 2 higher, so those zooms land on the same scale.
     * The view clamps anything above the tiles' max.
     */
    private static final float REPORTED_MAX_ZOOM_EXTRA = 2;
    private static final long DEFAULT_ANIMATION_MS = 400;
    private static final long CAMERA_IDLE_DELAY_MS = 200;

    private static boolean configured;
    private static ColorMatrixColorFilter nightFilter;

    /** Sets osmdroid up once: tile cache in the app's cache dir and a User-Agent naming the app (OSM tile policy). */
    public static void ensureConfigured(Context context) {
        if (configured) {
            return;
        }
        configured = true;
        final Context appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final IConfigurationProvider config = Configuration.getInstance();
        final File base = new File(appContext.getCacheDir(), "osmdroid");
        final File tiles = new File(base, "tiles");
        //noinspection ResultOfMethodCallIgnored
        tiles.mkdirs();
        config.setOsmdroidBasePath(base);
        config.setOsmdroidTileCache(tiles);
        config.setTileFileSystemCacheMaxBytes(100L * 1024 * 1024);
        config.setTileFileSystemCacheTrimBytes(80L * 1024 * 1024);
        config.setUserAgentValue(getUserAgent(appContext));
        config.setMapViewHardwareAccelerated(true);
        config.setDebugMode(false);
        config.setDebugTileProviders(false);
        config.setDebugMapTileDownloader(false);
    }

    private static String getUserAgent(Context context) {
        String appId = null;
        try {
            appId = ApplicationLoader.getApplicationId();
        } catch (Throwable ignore) {
        }
        if (TextUtils.isEmpty(appId)) {
            appId = context.getPackageName();
        }
        return "OwpenGram/" + BuildVars.BUILD_VERSION_STRING + " (Android; " + appId + ")";
    }

    /** The tile URL template of the account's server, or the public OSM tiles. */
    public static String getTileUrl(int account) {
        String url = null;
        if (account >= 0 && account < UserConfig.MAX_ACCOUNT_COUNT) {
            try {
                url = MessagesController.getInstance(account).owpengramMapTileUrl;
            } catch (Throwable e) {
                FileLog.e(e);
            }
        }
        return isValidTileUrl(url) ? url.trim() : OSM_TILE_URL;
    }

    /** The attribution for the account's tiles; always names the OpenStreetMap contributors. */
    public static String getAttribution(int account, String tileUrl) {
        String attribution = null;
        if (!OSM_TILE_URL.equals(tileUrl) && account >= 0 && account < UserConfig.MAX_ACCOUNT_COUNT) {
            try {
                attribution = MessagesController.getInstance(account).owpengramMapAttribution;
            } catch (Throwable e) {
                FileLog.e(e);
            }
        }
        if (TextUtils.isEmpty(attribution) || TextUtils.isEmpty(attribution = attribution.trim())) {
            return OSM_ATTRIBUTION;
        }
        if (attribution.toLowerCase(Locale.ROOT).contains("openstreetmap")) {
            return attribution;
        }
        return OSM_ATTRIBUTION + " · " + attribution;
    }

    static boolean isValidTileUrl(String url) {
        if (TextUtils.isEmpty(url)) {
            return false;
        }
        url = url.trim();
        final String lower = url.toLowerCase(Locale.ROOT);
        return (lower.startsWith("https://") || lower.startsWith("http://"))
            && url.contains("{z}") && url.contains("{x}") && url.contains("{y}");
    }

    @Override
    public void initializeMaps(Context context) {
        ensureConfigured(context);
    }

    @Override
    public IMapView onCreateMapView(Context context) {
        return onCreateMapView(context, UserConfig.selectedAccount);
    }

    @Override
    public IMapView onCreateMapView(Context context, int account) {
        ensureConfigured(context);
        final String url = getTileUrl(account);
        return new OSMMapView(context, url, getAttribution(account, url));
    }

    @Override
    public IMarkerOptions onCreateMarkerOptions() {
        return new OSMMarkerOptions();
    }

    @Override
    public ICircleOptions onCreateCircleOptions() {
        return new OSMCircleOptions();
    }

    @Override
    public ILatLngBoundsBuilder onCreateLatLngBoundsBuilder() {
        return new OSMLatLngBoundsBuilder();
    }

    @Override
    public ICameraUpdate newCameraUpdateLatLng(LatLng latLng) {
        return new OSMCameraUpdate(toGeo(latLng), null, null, 0);
    }

    @Override
    public ICameraUpdate newCameraUpdateLatLngZoom(LatLng latLng, float zoom) {
        return new OSMCameraUpdate(toGeo(latLng), (double) zoom, null, 0);
    }

    @Override
    public ICameraUpdate newCameraUpdateLatLngBounds(ILatLngBounds bounds, int padding) {
        return new OSMCameraUpdate(null, null, ((OSMLatLngBounds) bounds).toBoundingBox(), padding);
    }

    /** Every style Telegram loads for the map is a night one (mapstyle_night): the tiles get a dark color filter. */
    @Override
    public IMapStyleOptions loadRawResourceStyle(Context context, int resId) {
        return new OSMMapStyleOptions(true);
    }

    /** The in-app map needs no maps app: {@link AndroidUtilities#isMapsInstalled} lets every screen open. */
    @Override
    public String getMapsAppPackageName() {
        return null;
    }

    @Override
    public int getInstallMapsString() {
        return 0;
    }

    /** Raster OSM tiles only: no satellite imagery. */
    @Override
    public boolean supportsMapType(int mapType) {
        return mapType == MAP_TYPE_NORMAL;
    }

    private static GeoPoint toGeo(LatLng latLng) {
        return new GeoPoint(latLng.latitude, latLng.longitude);
    }

    private static ColorMatrixColorFilter getNightFilter() {
        if (nightFilter == null) {
            // inverted, then the hue turned back (water stays blue, land goes dark), a little dimmed
            final ColorMatrix matrix = new ColorMatrix(new float[]{
                -1, 0, 0, 0, 255,
                0, -1, 0, 0, 255,
                0, 0, -1, 0, 255,
                0, 0, 0, 1, 0
            });
            matrix.postConcat(hueRotation(180));
            final ColorMatrix dim = new ColorMatrix();
            dim.setScale(0.86f, 0.88f, 0.92f, 1f);
            matrix.postConcat(dim);
            nightFilter = new ColorMatrixColorFilter(matrix);
        }
        return nightFilter;
    }

    private static ColorMatrix hueRotation(float degrees) {
        final double radians = Math.toRadians(degrees);
        final float cos = (float) Math.cos(radians), sin = (float) Math.sin(radians);
        return new ColorMatrix(new float[]{
            0.213f + cos * 0.787f - sin * 0.213f, 0.715f - cos * 0.715f - sin * 0.715f, 0.072f - cos * 0.072f + sin * 0.928f, 0, 0,
            0.213f - cos * 0.213f + sin * 0.143f, 0.715f + cos * 0.285f + sin * 0.140f, 0.072f - cos * 0.072f - sin * 0.283f, 0, 0,
            0.213f - cos * 0.213f - sin * 0.787f, 0.715f - cos * 0.715f + sin * 0.715f, 0.072f + cos * 0.928f + sin * 0.072f, 0, 0,
            0, 0, 0, 1, 0
        });
    }

    /** {z}/{x}/{y} URL template; the cache is kept per template (the name is the cache key). */
    private static final class TemplateTileSource extends OnlineTileSourceBase {
        private final String template;

        TemplateTileSource(String template, String attribution) {
            super(OSM_TILE_URL.equals(template) ? "owpg-osm" : "owpg-" + Integer.toHexString(template.hashCode()),
                TILE_MIN_ZOOM, TILE_MAX_ZOOM, 256, ".png", new String[]{template}, attribution,
                OSM_TILE_URL.equals(template)
                    // https://operations.osmfoundation.org/policies/tiles/: few connections, no bulk or prefetching,
                    // a User-Agent that names the app
                    ? new TileSourcePolicy(2, TileSourcePolicy.FLAG_NO_BULK | TileSourcePolicy.FLAG_NO_PREVENTIVE | TileSourcePolicy.FLAG_USER_AGENT_MEANINGFUL)
                    : new TileSourcePolicy(4, TileSourcePolicy.FLAG_NO_BULK | TileSourcePolicy.FLAG_NO_PREVENTIVE));
            this.template = template;
        }

        @Override
        public String getTileURLString(long pMapTileIndex) {
            return template
                .replace("{z}", String.valueOf(MapTileIndex.getZoom(pMapTileIndex)))
                .replace("{x}", String.valueOf(MapTileIndex.getX(pMapTileIndex)))
                .replace("{y}", String.valueOf(MapTileIndex.getY(pMapTileIndex)));
        }
    }

    /** The tiles' attribution, always on the map, at the bottom left inside the map's padding (like Google's logo). */
    private static final class AttributionOverlay extends Overlay {
        private final String text;
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint backgroundPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bounds = new RectF();
        private int paddingLeft, paddingBottom, paddingRight;
        private boolean drawn;

        AttributionOverlay(String text) {
            this.text = text;
            textPaint.setTextSize(AndroidUtilities.dp(10));
            setNight(false);
        }

        void setNight(boolean night) {
            textPaint.setColor(night ? 0xffd0d4d9 : 0xff333333);
            backgroundPaint.setColor(night ? 0x99000000 : 0xb3ffffff);
        }

        void setPadding(int left, int bottom, int right) {
            paddingLeft = left;
            paddingBottom = bottom;
            paddingRight = right;
        }

        @Override
        public void draw(Canvas canvas, Projection projection) {
            final int width = projection.getWidth(), height = projection.getHeight();
            if (width <= 0 || height <= 0) {
                drawn = false;
                return;
            }
            final int margin = AndroidUtilities.dp(4), inset = AndroidUtilities.dp(3);
            final float available = Math.max(0, width - paddingLeft - paddingRight - 2 * margin - 2 * inset);
            final CharSequence shown = TextUtils.ellipsize(text, new android.text.TextPaint(textPaint), Math.max(available, AndroidUtilities.dp(40)), TextUtils.TruncateAt.END);
            final float textWidth = textPaint.measureText(shown, 0, shown.length());
            final Paint.FontMetrics fm = textPaint.getFontMetrics();
            final float textHeight = fm.descent - fm.ascent;
            final float left = paddingLeft + margin;
            final float bottom = height - paddingBottom - margin;
            bounds.set(left, bottom - textHeight - 2 * inset, left + textWidth + 2 * inset, bottom);
            projection.save(canvas, false, false);
            canvas.drawRoundRect(bounds, inset, inset, backgroundPaint);
            canvas.drawText(shown, 0, shown.length(), left + inset, bottom - inset - fm.descent, textPaint);
            projection.restore(canvas, false);
            drawn = true;
        }

        @Override
        public boolean onSingleTapConfirmed(MotionEvent e, MapView mapView) {
            if (drawn && bounds.contains(e.getX(), e.getY())) {
                try {
                    Browser.openUrl(mapView.getContext(), OSM_COPYRIGHT_URL);
                } catch (Exception ex) {
                    FileLog.e(ex);
                }
                return true;
            }
            return false;
        }
    }

    public static final class OSMMapView implements IMapView {
        private final MapView mapView;
        private final AttributionOverlay attributionOverlay;
        private final Handler handler = new Handler(Looper.getMainLooper());

        private ITouchInterceptor dispatchInterceptor;
        private ITouchInterceptor interceptInterceptor;
        private Runnable onLayoutListener;
        private Runnable onRedrawListener;
        private boolean redrawPosted;
        private final Runnable redrawRunnable = () -> {
            redrawPosted = false;
            if (onRedrawListener != null) {
                onRedrawListener.run();
            }
        };

        private OSMMapImpl map;
        private boolean touching;
        private boolean gestureReported;
        private boolean destroyed;

        private OSMMapView(Context context, String tileUrl, String attribution) {
            final TemplateTileSource tileSource = new TemplateTileSource(tileUrl, attribution);
            final MapTileProviderBasic tileProvider = new MapTileProviderBasic(context.getApplicationContext(), tileSource);
            mapView = new MapView(context, tileProvider) {
                @Override
                public boolean dispatchTouchEvent(MotionEvent ev) {
                    trackTouch(ev);
                    if (dispatchInterceptor != null) {
                        return dispatchInterceptor.onInterceptTouchEvent(ev, super::dispatchTouchEvent);
                    }
                    return super.dispatchTouchEvent(ev);
                }

                @Override
                public boolean onInterceptTouchEvent(MotionEvent ev) {
                    if (interceptInterceptor != null) {
                        return interceptInterceptor.onInterceptTouchEvent(ev, super::onInterceptTouchEvent);
                    }
                    return super.onInterceptTouchEvent(ev);
                }

                @Override
                protected void onLayout(boolean changed, int l, int t, int r, int b) {
                    super.onLayout(changed, l, t, r, b);
                    if (onLayoutListener != null) {
                        onLayoutListener.run();
                    }
                }
            };
            // The screens move the map view between parents: it is torn down in onDestroy, not on detach.
            mapView.setDestroyMode(false);
            mapView.setTilesScaledToDpi(true);
            mapView.setMultiTouchControls(true);
            mapView.getZoomController().setVisibility(CustomZoomButtonsController.Visibility.NEVER);
            mapView.setMinZoomLevel(VIEW_MIN_ZOOM);
            mapView.setMaxZoomLevel((double) TILE_MAX_ZOOM);
            mapView.setHorizontalMapRepetitionEnabled(true);
            mapView.setVerticalMapRepetitionEnabled(false);
            mapView.setScrollableAreaLimitLatitude(MapView.getTileSystem().getMaxLatitude(), MapView.getTileSystem().getMinLatitude(), 0);
            mapView.getController().setZoom(VIEW_MIN_ZOOM);

            attributionOverlay = new AttributionOverlay(attribution);
            mapView.getOverlays().add(attributionOverlay);

            mapView.getTileProvider().getTileRequestCompleteHandlers().add(new Handler(Looper.getMainLooper()) {
                @Override
                public void handleMessage(Message msg) {
                    if (msg.what == MapTileProviderBase.MAPTILE_SUCCESS_ID) {
                        if (map != null) {
                            map.onTileLoaded();
                        }
                        postRedraw();
                    }
                }
            });
            mapView.addMapListener(new MapListener() {
                @Override
                public boolean onScroll(ScrollEvent event) {
                    onCameraChanged();
                    return false;
                }

                @Override
                public boolean onZoom(ZoomEvent event) {
                    onCameraChanged();
                    return false;
                }
            });
        }

        private void trackTouch(MotionEvent ev) {
            final int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                touching = true;
                gestureReported = false;
                if (map != null) {
                    map.onGestureStarted();
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                touching = false;
                if (map != null) {
                    map.scheduleIdle();
                }
            }
        }

        private void onCameraChanged() {
            if (map != null) {
                if (touching && !gestureReported) {
                    gestureReported = true;
                    map.dispatchMoveStarted(OnCameraMoveStartedListener.REASON_GESTURE);
                }
                map.onCameraMoved();
            }
            postRedraw();
        }

        private void postRedraw() {
            if (onRedrawListener != null && !redrawPosted) {
                redrawPosted = true;
                handler.post(redrawRunnable);
            }
        }

        @Override
        public View getView() {
            return mapView;
        }

        @Override
        public void getMapAsync(Consumer<IMap> callback) {
            if (map == null) {
                map = new OSMMapImpl(this);
            }
            final OSMMapImpl result = map;
            handler.post(() -> {
                if (!destroyed) {
                    callback.accept(result);
                }
            });
        }

        @Override
        public void onResume() {
            if (!destroyed) {
                mapView.onResume();
            }
        }

        @Override
        public void onPause() {
            if (!destroyed) {
                mapView.onPause();
            }
        }

        /** No-op: the screens call it on a background thread first (to preload Google's map). */
        @Override
        public void onCreate(Bundle savedInstance) {
        }

        @Override
        public void onDestroy() {
            if (destroyed) {
                return;
            }
            destroyed = true;
            handler.removeCallbacksAndMessages(null);
            if (map != null) {
                map.release();
            }
            try {
                mapView.onDetach();
            } catch (Exception e) {
                FileLog.e(e);
            }
        }

        @Override
        public void onLowMemory() {
            try {
                mapView.getTileProvider().clearTileCache();
            } catch (Exception e) {
                FileLog.e(e);
            }
        }

        @Override
        public void setOnDispatchTouchEventInterceptor(ITouchInterceptor touchInterceptor) {
            dispatchInterceptor = touchInterceptor;
        }

        @Override
        public void setOnInterceptTouchEventInterceptor(ITouchInterceptor touchInterceptor) {
            interceptInterceptor = touchInterceptor;
        }

        @Override
        public void setOnLayoutListener(Runnable callback) {
            onLayoutListener = callback;
        }

        @Override
        public void setOnRedrawListener(Runnable callback) {
            onRedrawListener = callback;
        }
    }

    public static final class OSMMapImpl implements IMap {
        private final OSMMapView owner;
        private final MapView mapView;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Map<Marker, OSMMarker> markers = new HashMap<>();
        private final List<Polygon> circles = new ArrayList<>();

        private MyLocationNewOverlay myLocationOverlay;
        private boolean myLocationEnabled;
        private Consumer<Location> myLocationListener;
        private OnMarkerClickListener markerClickListener;
        private OnCameraMoveStartedListener cameraMoveStartedListener;
        private Runnable cameraMoveListener;
        private Runnable cameraIdleListener;
        private Runnable mapLoadedCallback;
        private boolean mapLoaded;
        private boolean night;
        private int paddingLeft, paddingTop, paddingRight, paddingBottom;
        private GeoPoint lastTarget = new GeoPoint(0.0, 0.0);

        private ICancelableCallback pendingCallback;
        private final Runnable pendingFinish = () -> {
            final ICancelableCallback callback = pendingCallback;
            pendingCallback = null;
            if (callback != null) {
                callback.onFinish();
            }
        };
        private final Runnable idleRunnable = () -> {
            if (cameraIdleListener != null) {
                cameraIdleListener.run();
            }
        };
        private final Runnable loadedFallback = this::onTileLoaded;

        private OSMMapImpl(OSMMapView owner) {
            this.owner = owner;
            this.mapView = owner.mapView;
            // a map with no tiles at all (offline) counts as loaded a little later
            handler.postDelayed(loadedFallback, 3000);
        }

        void release() {
            handler.removeCallbacksAndMessages(null);
            pendingCallback = null;
            if (myLocationOverlay != null) {
                myLocationOverlay.disableMyLocation();
            }
        }

        void onTileLoaded() {
            if (mapLoaded) {
                return;
            }
            mapLoaded = true;
            handler.removeCallbacks(loadedFallback);
            if (mapLoadedCallback != null) {
                final Runnable callback = mapLoadedCallback;
                handler.post(callback);
            }
        }

        void onGestureStarted() {
            cancelPendingCallback();
            handler.removeCallbacks(idleRunnable);
        }

        void dispatchMoveStarted(int reason) {
            if (cameraMoveStartedListener != null) {
                cameraMoveStartedListener.onCameraMoveStarted(reason);
            }
        }

        void onCameraMoved() {
            if (cameraMoveListener != null) {
                cameraMoveListener.run();
            }
            scheduleIdle();
        }

        void scheduleIdle() {
            handler.removeCallbacks(idleRunnable);
            if (!owner.touching) {
                handler.postDelayed(idleRunnable, CAMERA_IDLE_DELAY_MS);
            }
        }

        private void cancelPendingCallback() {
            handler.removeCallbacks(pendingFinish);
            final ICancelableCallback callback = pendingCallback;
            pendingCallback = null;
            if (callback != null) {
                callback.onCancel();
            }
        }

        private double clampZoom(double zoom) {
            return Math.max(VIEW_MIN_ZOOM, Math.min(TILE_MAX_ZOOM, zoom));
        }

        private void applyCamera(ICameraUpdate update, boolean animate, long durationMs, ICancelableCallback callback) {
            final OSMCameraUpdate u = (OSMCameraUpdate) update;
            if (u.bounds != null && (!mapView.isLayoutOccurred() || mapView.getWidth() <= 0 || mapView.getHeight() <= 0)) {
                // bounds need the view's size
                mapView.addOnFirstLayoutListener((v, left, top, right, bottom) -> applyCamera(update, animate, durationMs, callback));
                return;
            }
            cancelPendingCallback();
            final GeoPoint target;
            final double zoom;
            if (u.bounds != null) {
                final int width = mapView.getWidth() - paddingLeft - paddingRight - 2 * u.padding;
                final int height = mapView.getHeight() - paddingTop - paddingBottom - 2 * u.padding;
                double z = MapView.getTileSystem().getBoundingBoxZoom(u.bounds, Math.max(1, width), Math.max(1, height));
                if (z == Double.MIN_VALUE || Double.isNaN(z) || Double.isInfinite(z)) {
                    z = TILE_MAX_ZOOM;
                }
                zoom = clampZoom(z);
                target = new GeoPoint(u.bounds.getCenterLatitude(), u.bounds.getCenterLongitude());
            } else {
                target = u.target;
                zoom = u.zoom != null ? clampZoom(u.zoom) : mapView.getZoomLevelDouble();
            }
            lastTarget = target;
            dispatchMoveStarted(OnCameraMoveStartedListener.REASON_DEVELOPER_ANIMATION);
            if (animate && mapView.isLayoutOccurred()) {
                final long duration = durationMs > 0 ? durationMs : DEFAULT_ANIMATION_MS;
                mapView.getController().animateTo(target, zoom, duration);
                if (callback != null) {
                    pendingCallback = callback;
                    handler.postDelayed(pendingFinish, duration + 32);
                }
            } else {
                mapView.getController().stopAnimation(false);
                mapView.getController().setZoom(zoom);
                mapView.getController().setCenter(target);
                if (callback != null) {
                    pendingCallback = callback;
                    handler.post(pendingFinish);
                }
            }
            scheduleIdle();
        }

        @Override
        public void setMapType(int mapType) {
            // raster OSM tiles only; satellite/hybrid aren't offered (see supportsMapType)
        }

        @Override
        public void animateCamera(ICameraUpdate update) {
            applyCamera(update, true, 0, null);
        }

        @Override
        public void animateCamera(ICameraUpdate update, ICancelableCallback callback) {
            applyCamera(update, true, 0, callback);
        }

        @Override
        public void animateCamera(ICameraUpdate update, int duration, ICancelableCallback callback) {
            applyCamera(update, true, duration, callback);
        }

        @Override
        public void moveCamera(ICameraUpdate update) {
            applyCamera(update, false, 0, null);
        }

        @Override
        public float getMaxZoomLevel() {
            return TILE_MAX_ZOOM + REPORTED_MAX_ZOOM_EXTRA;
        }

        @Override
        public float getMinZoomLevel() {
            return (float) VIEW_MIN_ZOOM;
        }

        @SuppressLint("MissingPermission")
        @Override
        public void setMyLocationEnabled(boolean enabled) {
            myLocationEnabled = enabled;
            if (enabled) {
                final Context context = mapView.getContext();
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                    && ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    return;
                }
                if (myLocationOverlay == null) {
                    final GpsMyLocationProvider provider = new GpsMyLocationProvider(context.getApplicationContext());
                    provider.addLocationSource(LocationManager.NETWORK_PROVIDER);
                    myLocationOverlay = new MyLocationNewOverlay(provider, mapView) {
                        @Override
                        public void onLocationChanged(Location location, IMyLocationProvider source) {
                            super.onLocationChanged(location, source);
                            if (location != null) {
                                AndroidUtilities.runOnUIThread(() -> {
                                    if (myLocationListener != null && myLocationEnabled) {
                                        myLocationListener.accept(location);
                                    }
                                });
                            }
                        }
                    };
                    final Bitmap dot = createLocationDot();
                    myLocationOverlay.setDirectionArrow(dot, dot);
                    myLocationOverlay.setPersonAnchor(0.5f, 0.5f);
                    myLocationOverlay.setDirectionAnchor(0.5f, 0.5f);
                    myLocationOverlay.setDrawAccuracyEnabled(true);
                    addOverlayBelowTop(myLocationOverlay, true);
                }
                myLocationOverlay.enableMyLocation();
            } else if (myLocationOverlay != null) {
                myLocationOverlay.disableMyLocation();
                mapView.getOverlays().remove(myLocationOverlay);
                myLocationOverlay.onDetach(mapView);
                myLocationOverlay = null;
            }
            mapView.invalidate();
        }

        private static Bitmap createLocationDot() {
            final int size = AndroidUtilities.dp(18);
            final Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            final Canvas canvas = new Canvas(bitmap);
            final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(0x40000000);
            canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint);
            paint.setColor(0xffffffff);
            canvas.drawCircle(size / 2f, size / 2f, size / 2f - AndroidUtilities.dp(1), paint);
            paint.setColor(0xff4285f4);
            canvas.drawCircle(size / 2f, size / 2f, size / 2f - AndroidUtilities.dp(3.5f), paint);
            return bitmap;
        }

        /**
         * Draw order, bottom to top: circles, markers, my location, the attribution. Circles go after the circles;
         * the rest goes under my location and the attribution ({@code top} = under the attribution only).
         */
        private void addOverlayBelowTop(Overlay overlay, boolean onlyUnderAttribution) {
            final List<Overlay> overlays = mapView.getOverlays();
            int index = overlays.indexOf(owner.attributionOverlay);
            if (!onlyUnderAttribution && myLocationOverlay != null) {
                final int myIndex = overlays.indexOf(myLocationOverlay);
                if (myIndex >= 0 && (index < 0 || myIndex < index)) {
                    index = myIndex;
                }
            }
            if (index < 0) {
                overlays.add(overlay);
            } else {
                overlays.add(index, overlay);
            }
        }

        @Override
        public IUISettings getUiSettings() {
            return new OSMUISettings(mapView);
        }

        @Override
        public void setOnCameraIdleListener(Runnable callback) {
            cameraIdleListener = callback;
        }

        @Override
        public void setOnCameraMoveStartedListener(OnCameraMoveStartedListener onCameraMoveStartedListener) {
            cameraMoveStartedListener = onCameraMoveStartedListener;
        }

        @Override
        public CameraPosition getCameraPosition() {
            final GeoPoint target;
            if (mapView.isLayoutOccurred()) {
                target = mapView.getProjection().getCurrentCenter();
            } else {
                target = lastTarget;
            }
            return new CameraPosition(new LatLng(target.getLatitude(), target.getLongitude()), (float) mapView.getZoomLevelDouble());
        }

        @Override
        public void setOnMapLoadedCallback(Runnable callback) {
            mapLoadedCallback = callback;
            if (mapLoaded && callback != null) {
                handler.post(callback);
            }
        }

        @Override
        public IProjection getProjection() {
            return new OSMProjection(mapView);
        }

        /** Google's padding: the camera's centre is the centre of the padded area, the attribution stays inside it. */
        @Override
        public void setPadding(int left, int top, int right, int bottom) {
            if (paddingLeft == left && paddingTop == top && paddingRight == right && paddingBottom == bottom) {
                return;
            }
            final GeoPoint center = mapView.isLayoutOccurred() ? new GeoPoint(mapView.getProjection().getCurrentCenter()) : null;
            paddingLeft = left;
            paddingTop = top;
            paddingRight = right;
            paddingBottom = bottom;
            mapView.setMapCenterOffset((left - right) / 2, (top - bottom) / 2);
            owner.attributionOverlay.setPadding(left, bottom, right);
            if (center != null) {
                mapView.setExpectedCenter(center);
            }
            mapView.invalidate();
        }

        @Override
        public void setMapStyle(IMapStyleOptions style) {
            night = style instanceof OSMMapStyleOptions && ((OSMMapStyleOptions) style).night;
            final TilesOverlay tiles = mapView.getOverlayManager().getTilesOverlay();
            tiles.setColorFilter(night ? getNightFilter() : null);
            tiles.setLoadingBackgroundColor(night ? 0xff1d2024 : 0xffe8e6e1);
            tiles.setLoadingLineColor(night ? 0xff2a2e33 : 0xffd8d5cf);
            owner.attributionOverlay.setNight(night);
            mapView.invalidate();
            owner.postRedraw();
        }

        @Override
        public IMarker addMarker(IMarkerOptions markerOptions) {
            final OSMMarkerOptions options = (OSMMarkerOptions) markerOptions;
            final Marker marker = new Marker(mapView);
            marker.setInfoWindow(null);
            marker.setPanToView(false);
            if (options.position != null) {
                marker.setPosition(options.position);
            }
            final Drawable icon = options.createIcon(mapView.getContext());
            if (icon != null) {
                marker.setIcon(icon);
            }
            marker.setAnchor(options.anchorU, options.anchorV);
            marker.setFlat(options.flat);
            if (options.title != null) {
                marker.setTitle(options.title);
            }
            if (options.snippet != null) {
                marker.setSnippet(options.snippet);
            }
            final OSMMarker abs = new OSMMarker(marker);
            marker.setOnMarkerClickListener((m, mv) -> markerClickListener == null || markerClickListener.onClick(abs));
            markers.put(marker, abs);
            addOverlayBelowTop(marker, false);
            mapView.invalidate();
            owner.postRedraw();
            return abs;
        }

        @Override
        public ICircle addCircle(ICircleOptions circleOptions) {
            final OSMCircleOptions options = (OSMCircleOptions) circleOptions;
            final Polygon polygon = new Polygon();
            polygon.setOnClickListener((p, mv, point) -> false);
            polygon.getFillPaint().setColor(options.fillColor);
            final Paint outline = polygon.getOutlinePaint();
            outline.setColor(options.strokeColor);
            outline.setStrokeWidth(options.strokeWidth);
            outline.setPathEffect(options.createPathEffect());
            final OSMCircle circle = new OSMCircle(polygon, options.center != null ? options.center : new GeoPoint(0.0, 0.0), options.radius);
            mapView.getOverlays().add(circles.size(), polygon);
            circles.add(polygon);
            mapView.invalidate();
            owner.postRedraw();
            return circle;
        }

        @Override
        public void setOnMyLocationChangeListener(Consumer<Location> callback) {
            myLocationListener = callback;
        }

        @Override
        public void setOnMarkerClickListener(OnMarkerClickListener markerClickListener) {
            this.markerClickListener = markerClickListener;
        }

        @Override
        public void setOnCameraMoveListener(Runnable callback) {
            cameraMoveListener = callback;
        }

        public final class OSMMarker implements IMarker {
            private final Marker marker;
            private Object tag;

            private OSMMarker(Marker marker) {
                this.marker = marker;
            }

            @Override
            public Object getTag() {
                return tag;
            }

            @Override
            public void setTag(Object tag) {
                this.tag = tag;
            }

            @Override
            public LatLng getPosition() {
                final GeoPoint p = marker.getPosition();
                return new LatLng(p.getLatitude(), p.getLongitude());
            }

            @Override
            public void setPosition(LatLng latLng) {
                marker.setPosition(toGeo(latLng));
                mapView.invalidate();
                owner.postRedraw();
            }

            /** Google's rotation is clockwise, osmdroid's counter-clockwise. */
            @Override
            public void setRotation(float rotation) {
                marker.setRotation(-rotation);
                mapView.invalidate();
                owner.postRedraw();
            }

            @Override
            public void setIcon(Bitmap bitmap) {
                marker.setIcon(new BitmapDrawable(mapView.getResources(), bitmap));
                mapView.invalidate();
                owner.postRedraw();
            }

            @Override
            public void setIcon(int resId) {
                final Drawable drawable = ContextCompat.getDrawable(mapView.getContext(), resId);
                if (drawable != null) {
                    marker.setIcon(drawable);
                    mapView.invalidate();
                    owner.postRedraw();
                }
            }

            @Override
            public void remove() {
                marker.remove(mapView);
                markers.remove(marker);
                mapView.invalidate();
                owner.postRedraw();
            }
        }

        public final class OSMCircle implements ICircle {
            private final Polygon polygon;
            private GeoPoint center;
            private double radius;

            private OSMCircle(Polygon polygon, GeoPoint center, double radius) {
                this.polygon = polygon;
                this.center = center;
                this.radius = radius;
                updatePoints();
            }

            private void updatePoints() {
                polygon.setPoints(Polygon.pointsAsCircle(center, Math.max(radius, 0.1)));
                mapView.invalidate();
                owner.postRedraw();
            }

            @Override
            public void setStrokeColor(int color) {
                polygon.getOutlinePaint().setColor(color);
                mapView.invalidate();
            }

            @Override
            public void setFillColor(int color) {
                polygon.getFillPaint().setColor(color);
                mapView.invalidate();
            }

            @Override
            public void setRadius(double radius) {
                this.radius = radius;
                updatePoints();
            }

            @Override
            public double getRadius() {
                return radius;
            }

            @Override
            public void setCenter(LatLng latLng) {
                center = toGeo(latLng);
                updatePoints();
            }

            @Override
            public void remove() {
                mapView.getOverlays().remove(polygon);
                circles.remove(polygon);
                polygon.onDetach(mapView);
                mapView.invalidate();
                owner.postRedraw();
            }
        }
    }

    public static final class OSMProjection implements IProjection {
        private final MapView mapView;

        private OSMProjection(MapView mapView) {
            this.mapView = mapView;
        }

        @Override
        public Point toScreenLocation(LatLng latLng) {
            return mapView.getProjection().toPixels(toGeo(latLng), null);
        }
    }

    public static final class OSMUISettings implements IUISettings {
        private final MapView mapView;

        private OSMUISettings(MapView mapView) {
            this.mapView = mapView;
        }

        @Override
        public void setZoomControlsEnabled(boolean enabled) {
            mapView.getZoomController().setVisibility(enabled ? CustomZoomButtonsController.Visibility.SHOW_AND_FADEOUT : CustomZoomButtonsController.Visibility.NEVER);
        }

        /** The screens draw their own buttons; the map has none. */
        @Override
        public void setMyLocationButtonEnabled(boolean enabled) {
        }

        /** The map is never rotated: no compass needed. */
        @Override
        public void setCompassEnabled(boolean enabled) {
        }
    }

    public static final class OSMCircleOptions implements ICircleOptions {
        private GeoPoint center;
        private double radius;
        private int strokeColor = 0xff000000;
        private int fillColor = 0;
        private float strokeWidth = 10;
        private List<PatternItem> pattern;

        private OSMCircleOptions() {
        }

        @Override
        public ICircleOptions center(LatLng latLng) {
            center = toGeo(latLng);
            return this;
        }

        @Override
        public ICircleOptions radius(double radius) {
            this.radius = radius;
            return this;
        }

        @Override
        public ICircleOptions strokeColor(int color) {
            strokeColor = color;
            return this;
        }

        @Override
        public ICircleOptions fillColor(int color) {
            fillColor = color;
            return this;
        }

        @Override
        public ICircleOptions strokePattern(List<PatternItem> patternItems) {
            pattern = patternItems;
            return this;
        }

        @Override
        public ICircleOptions strokeWidth(int width) {
            strokeWidth = width;
            return this;
        }

        /** Google's dash/gap pattern (pixels) as a DashPathEffect, which starts with a dash. */
        private DashPathEffect createPathEffect() {
            if (pattern == null || pattern.isEmpty()) {
                return null;
            }
            final ArrayList<Float> intervals = new ArrayList<>();
            float leadingGap = 0;
            boolean lastDash = false;
            for (PatternItem item : pattern) {
                final boolean dash = item instanceof PatternItem.Dash;
                final float length = dash ? ((PatternItem.Dash) item).length : item instanceof PatternItem.Gap ? ((PatternItem.Gap) item).length : 0;
                if (length <= 0) {
                    continue;
                }
                if (intervals.isEmpty()) {
                    if (!dash) {
                        leadingGap += length;
                        continue;
                    }
                    intervals.add(length);
                } else if (dash == lastDash) {
                    intervals.set(intervals.size() - 1, intervals.get(intervals.size() - 1) + length);
                } else {
                    intervals.add(length);
                }
                lastDash = dash;
            }
            if (intervals.isEmpty()) {
                return null;
            }
            if (leadingGap > 0) {
                if (intervals.size() % 2 == 0) {
                    intervals.set(intervals.size() - 1, intervals.get(intervals.size() - 1) + leadingGap);
                } else {
                    intervals.add(leadingGap);
                }
            } else if (intervals.size() % 2 == 1) {
                intervals.add(0f);
            }
            final float[] array = new float[intervals.size()];
            for (int i = 0; i < array.length; i++) {
                array[i] = intervals.get(i);
            }
            return new DashPathEffect(array, 0);
        }
    }

    public static final class OSMMarkerOptions implements IMarkerOptions {
        private GeoPoint position;
        private Bitmap iconBitmap;
        private int iconResId;
        private float anchorU = Marker.ANCHOR_CENTER, anchorV = Marker.ANCHOR_BOTTOM;
        private String title, snippet;
        private boolean flat;

        private OSMMarkerOptions() {
        }

        private Drawable createIcon(Context context) {
            if (iconBitmap != null) {
                return new BitmapDrawable(context.getResources(), iconBitmap);
            }
            if (iconResId != 0) {
                return ContextCompat.getDrawable(context, iconResId);
            }
            return null;
        }

        @Override
        public IMarkerOptions position(LatLng latLng) {
            position = toGeo(latLng);
            return this;
        }

        @Override
        public IMarkerOptions icon(Bitmap bitmap) {
            iconBitmap = bitmap;
            iconResId = 0;
            return this;
        }

        @Override
        public IMarkerOptions icon(int resId) {
            iconResId = resId;
            iconBitmap = null;
            return this;
        }

        @Override
        public IMarkerOptions anchor(float lat, float lng) {
            anchorU = lat;
            anchorV = lng;
            return this;
        }

        @Override
        public IMarkerOptions title(String title) {
            this.title = title;
            return this;
        }

        @Override
        public IMarkerOptions snippet(String snippet) {
            this.snippet = snippet;
            return this;
        }

        @Override
        public IMarkerOptions flat(boolean flat) {
            this.flat = flat;
            return this;
        }
    }

    public static final class OSMLatLngBoundsBuilder implements ILatLngBoundsBuilder {
        private double north = -90, south = 90, east = -180, west = 180;
        private boolean empty = true;

        private OSMLatLngBoundsBuilder() {
        }

        @Override
        public ILatLngBoundsBuilder include(LatLng latLng) {
            north = Math.max(north, latLng.latitude);
            south = Math.min(south, latLng.latitude);
            east = Math.max(east, latLng.longitude);
            west = Math.min(west, latLng.longitude);
            empty = false;
            return this;
        }

        @Override
        public ILatLngBounds build() {
            if (empty) {
                return new OSMLatLngBounds(0, 0, 0, 0);
            }
            return new OSMLatLngBounds(north, east, south, west);
        }
    }

    public static final class OSMLatLngBounds implements ILatLngBounds {
        private final double north, east, south, west;

        private OSMLatLngBounds(double north, double east, double south, double west) {
            this.north = north;
            this.east = east;
            this.south = south;
            this.west = west;
        }

        BoundingBox toBoundingBox() {
            final double maxLat = MapView.getTileSystem().getMaxLatitude(), minLat = MapView.getTileSystem().getMinLatitude();
            return new BoundingBox(Math.min(maxLat, north), east, Math.max(minLat, south), west);
        }

        @Override
        public LatLng getCenter() {
            return new LatLng((north + south) / 2, (east + west) / 2);
        }
    }

    public static final class OSMCameraUpdate implements ICameraUpdate {
        private final GeoPoint target;
        private final Double zoom;
        private final BoundingBox bounds;
        private final int padding;

        private OSMCameraUpdate(GeoPoint target, Double zoom, BoundingBox bounds, int padding) {
            this.target = target;
            this.zoom = zoom;
            this.bounds = bounds;
            this.padding = padding;
        }
    }

    public static final class OSMMapStyleOptions implements IMapStyleOptions {
        private final boolean night;

        private OSMMapStyleOptions(boolean night) {
            this.night = night;
        }
    }
}
