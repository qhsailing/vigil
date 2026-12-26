package com.vigil.app;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SortedList;
import androidx.recyclerview.widget.SortedListAdapterCallback;
import com.google.android.material.checkbox.MaterialCheckBox;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Recycled multi-choice adapter for choosing watched notification apps. */
final class AppPickerAdapter extends RecyclerView.Adapter<AppPickerAdapter.Holder> {
    interface Listener {
        void onToggle(String packageName, boolean checked);
    }

    private record Item(FcmAppScanner.AppEntry app, boolean pinned, boolean checked) {}

    private final Context context;
    private final Listener listener;
    private final SortedList<Item> items = new SortedList<>(Item.class, new SortedListAdapterCallback<Item>(this) {
        @Override public int compare(Item a, Item b) {
            return AppPickerFilter.compare(a.app(), a.pinned(), b.app(), b.pinned());
        }
        @Override public boolean areItemsTheSame(Item a, Item b) {
            return a.app().packageName.equals(b.app().packageName);
        }
        @Override public boolean areContentsTheSame(Item a, Item b) {
            return a.checked() == b.checked()
                    && a.app().declaresFcm == b.app().declaresFcm
                    && a.app().label.equals(b.app().label);
        }
    });
    private Set<String> selected = Collections.emptySet();

    AppPickerAdapter(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    void submit(List<FcmAppScanner.AppEntry> nextItems, Set<String> nextSelected, Set<String> pinned) {
        selected = new HashSet<>(nextSelected);
        Item[] updated = new Item[nextItems.size()];
        for (int i = 0; i < updated.length; i++) {
            FcmAppScanner.AppEntry app = nextItems.get(i);
            updated[i] = new Item(app, pinned.contains(app.packageName), selected.contains(app.packageName));
        }
        // Search results share a sort order. Merge adjacent insertions and removals by position.
        items.replaceAll(updated, true);
    }

    @Override public int getItemCount() { return items.size(); }

    @Override
    public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
        return new Holder(LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_picker_app, parent, false));
    }

    @Override
    public void onBindViewHolder(Holder holder, int position) {
        Item item = items.get(position);
        FcmAppScanner.AppEntry app = item.app();
        holder.bound = app;
        holder.itemView.setTag("picker:" + app.packageName);
        holder.icon.setImageDrawable(AppIconCache.load(context, app.packageName));
        holder.title.setText(app.label);
        holder.subtitle.setText(app.declaresFcm
                ? context.getString(R.string.picker_fcm_subtitle, app.packageName)
                : app.packageName);
        holder.checkBox.setChecked(item.checked());
    }

    final class Holder extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView title;
        final TextView subtitle;
        final MaterialCheckBox checkBox;
        FcmAppScanner.AppEntry bound;

        Holder(View view) {
            super(view);
            icon = view.findViewById(R.id.pickerAppIcon);
            title = view.findViewById(R.id.pickerAppTitle);
            subtitle = view.findViewById(R.id.pickerAppSubtitle);
            checkBox = view.findViewById(R.id.pickerAppCheck);
            view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override
                public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setCheckable(true);
                    info.setChecked(bound != null && selected.contains(bound.packageName));
                }
            });
            view.setOnClickListener(v -> {
                if (bound == null) return;
                boolean next = !selected.contains(bound.packageName);
                listener.onToggle(bound.packageName, next);
            });
        }
    }
}
