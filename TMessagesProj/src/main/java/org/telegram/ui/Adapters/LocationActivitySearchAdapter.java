/*
 * This is the source code of Telegram for Android v. 5.x.x
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.ui.Adapters;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.GraySectionCell;
import org.telegram.ui.Cells.LocationCell;
import org.telegram.ui.Components.FlickerLoadingView;
import org.telegram.ui.Components.RecyclerListView;

import androidx.recyclerview.widget.RecyclerView;

public class LocationActivitySearchAdapter extends BaseLocationAdapter {

    private static final int VIEW_TYPE_LOCATION = 0;
    private static final int VIEW_TYPE_SECTION = 1;

    private Context mContext;
    private Theme.ResourcesProvider resourcesProvider;

    private boolean myLocationDenied = false;
    public void setMyLocationDenied(boolean myLocationDenied) {
        if (this.myLocationDenied == myLocationDenied)
            return;
        this.myLocationDenied = myLocationDenied;
    }

    private FlickerLoadingView globalGradientView;
    public LocationActivitySearchAdapter(Context context, Theme.ResourcesProvider resourcesProvider, boolean stories, boolean biz) {
        super(stories, biz);

        mContext = context;
        this.resourcesProvider = resourcesProvider;

        globalGradientView = new FlickerLoadingView(context);
        globalGradientView.setIsSingleCell(true);
    }

    // OwpenGram: addresses (the Geocoder) under "Location on map", then places (the server's venue bot) under
    // "Or choose a venue"; places alone (a nearby search) have no header
    @Override
    public int getItemCount() {
        if (locations.isEmpty() && places.isEmpty()) {
            return isSearching() ? 3 : 0;
        }
        return getLocationsCount() + getPlacesCount();
    }

    private int getLocationsCount() {
        return locations.isEmpty() ? 0 : 1 + locations.size();
    }

    private int getPlacesCount() {
        if (places.isEmpty()) {
            return 0;
        }
        return (locations.isEmpty() ? 0 : 1) + places.size();
    }

    public boolean isEmpty() { return locations.isEmpty() && places.isEmpty(); }

    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
        View view;
        if (viewType == VIEW_TYPE_LOCATION) {
            view = new LocationCell(mContext, false, resourcesProvider);
        } else {
            view = new GraySectionCell(mContext, resourcesProvider);
        }
        return new RecyclerListView.Holder(view);
    }

    @Override
    public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
        if (holder.getItemViewType() == VIEW_TYPE_LOCATION) {
            final TLRPC.TL_messageMediaVenue place = getItem(position);
            int color = place != null ? 2 : position;
            if (place != null && isPlace(place)) {
                color = places.indexOf(place);
            }
            LocationCell locationCell = (LocationCell) holder.itemView;
            locationCell.setLocation(place, color, position != getItemCount() - 1 && position + 1 != getLocationsCount());
        } else if (holder.getItemViewType() == VIEW_TYPE_SECTION) {
            ((GraySectionCell) holder.itemView).setText(position == 0 && !locations.isEmpty() ? LocaleController.getString(R.string.LocationOnMap) : LocaleController.getString(R.string.NearbyVenue));
        }
    }

    @Override
    public int getItemViewType(int position) {
        if (position == 0 && !locations.isEmpty()) {
            return VIEW_TYPE_SECTION;
        }
        if (!locations.isEmpty() && !places.isEmpty() && position == getLocationsCount()) {
            return VIEW_TYPE_SECTION;
        }
        return VIEW_TYPE_LOCATION;
    }

    public TLRPC.TL_messageMediaVenue getItem(int position) {
        if (locations.isEmpty() && places.isEmpty()) {
            return null;
        }
        if (!locations.isEmpty()) {
            position--;
            if (position >= 0 && position < locations.size()) {
                return locations.get(position);
            }
            position -= locations.size();
            if (!places.isEmpty()) {
                position--;
            }
        }
        if (position >= 0 && position < places.size()) {
            return places.get(position);
        }
        return null;
    }

    @Override
    public boolean isEnabled(RecyclerView.ViewHolder holder) {
        return true;
    }
}
