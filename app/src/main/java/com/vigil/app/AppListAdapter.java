package com.vigil.app;

import android.content.res.ColorStateList;
import android.view.*;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.color.MaterialColors;
import java.util.*;

/** Recycles app diagnostic rows on the Apps tab. */
final class AppListAdapter extends RecyclerView.Adapter<AppListAdapter.Holder> {
    private final MainActivity activity;
    private List<AppDiagnostics> rows = Collections.emptyList();
    private Set<String> chosen = Collections.emptySet();
    private Map<String, AppDetailEvidenceUiModel.Kind> runtimeEvidence = Collections.emptyMap();
    AppListAdapter(MainActivity activity) { this.activity = activity; }
    AppDiagnostics row(int index) { return rows.get(index); }
    void submit(List<AppDiagnostics> next, Set<String> selection) {
        submit(next, selection, Collections.emptyMap());
    }
    void submit(
            List<AppDiagnostics> next,
            Set<String> selection,
            Map<String, AppDetailEvidenceUiModel.Kind> nextEvidence) {
        List<AppDiagnostics> before = rows;
        Set<String> oldSelection = chosen;
        Map<String, AppDetailEvidenceUiModel.Kind> oldEvidence = runtimeEvidence;
        List<AppDiagnostics> copy = new ArrayList<>(next);
        Set<String> selected = new HashSet<>(selection);
        Map<String, AppDetailEvidenceUiModel.Kind> sanitizedEvidence = copyEvidence(nextEvidence);
        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return before.size(); }
            @Override public int getNewListSize() { return copy.size(); }
            @Override public boolean areItemsTheSame(int oldIndex, int newIndex) {
                return before.get(oldIndex).app.packageName.equals(copy.get(newIndex).app.packageName);
            }
            @Override public boolean areContentsTheSame(int oldIndex, int newIndex) {
                AppDiagnostics a = before.get(oldIndex), b = copy.get(newIndex);
                return a.app.label.equals(b.app.label) && a.app.declaresFcm == b.app.declaresFcm &&
                        a.autostart == b.autostart && Objects.equals(a.inSystemList, b.inSystemList) &&
                        Objects.equals(a.lockedInRecents, b.lockedInRecents) &&
                        Objects.equals(a.notificationPermission, b.notificationPermission) &&
                        Objects.equals(a.ignoresDoze, b.ignoresDoze) && Objects.equals(a.stopped, b.stopped) &&
                        oldSelection.contains(a.app.packageName) == selected.contains(b.app.packageName) &&
                        oldEvidence.getOrDefault(a.app.packageName, AppDetailEvidenceUiModel.Kind.HIDDEN)
                                == sanitizedEvidence.getOrDefault(b.app.packageName, AppDetailEvidenceUiModel.Kind.HIDDEN);
            }
        });
        rows = copy;
        chosen = selected;
        runtimeEvidence = sanitizedEvidence;
        diff.dispatchUpdatesTo(this);
    }
    private static Map<String, AppDetailEvidenceUiModel.Kind> copyEvidence(
            Map<String, AppDetailEvidenceUiModel.Kind> source) {
        if (source == null || source.isEmpty()) return Collections.emptyMap();
        Map<String, AppDetailEvidenceUiModel.Kind> copy = new HashMap<>();
        for (Map.Entry<String, AppDetailEvidenceUiModel.Kind> entry : source.entrySet()) {
            String pkg = entry.getKey();
            AppDetailEvidenceUiModel.Kind kind = entry.getValue();
            if (pkg != null && !pkg.isEmpty() && kind != null && kind != AppDetailEvidenceUiModel.Kind.HIDDEN) {
                copy.put(pkg, kind);
            }
        }
        return copy.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(copy);
    }
    @Override public int getItemCount() { return rows.size(); }
    @Override public Holder onCreateViewHolder(ViewGroup parent, int type) {
        return new Holder(LayoutInflater.from(parent.getContext()).inflate(R.layout.app_row, parent, false));
    }
    @Override public void onBindViewHolder(Holder holder, int position) {
        AppDiagnostics row = rows.get(position);
        boolean attention = row.needsAttention();
        boolean watched = chosen.contains(row.app.packageName);
        AppDetailEvidenceUiModel.Kind evidenceKind =
                runtimeEvidence.getOrDefault(row.app.packageName, AppDetailEvidenceUiModel.Kind.HIDDEN);
        int evidenceLabelRes = AppDetailEvidenceUiModel.listBadgeStringRes(evidenceKind);
        holder.bound = row;
        holder.itemView.setTag("app:" + row.app.packageName);
        holder.icon.setImageDrawable(AppIconCache.load(activity, row.app.packageName));
        holder.title.setText(row.app.label);
        holder.packageName.setText(row.app.packageName);
        holder.fcm.setText(row.app.declaresFcm ? R.string.fcm_detected : R.string.fcm_not_detected);
        holder.autostart.setText(activity.getString(R.string.auto_label, activity.getString(activity.autoLabel(row.autostart))));
        holder.list.setText(activity.getString(R.string.list_label, activity.flag(row.inSystemList, R.string.listed, R.string.not_listed)));
        holder.locked.setText(activity.getString(R.string.recents_lock_label,
                activity.flag(row.lockedInRecents, R.string.recents_locked, R.string.recents_not_locked)));
        holder.notifications.setText(activity.getString(R.string.notifications_label, activity.getString(activity.notificationLabel(row))));

        int errorColor = MaterialColors.getColor(holder.itemView, androidx.appcompat.R.attr.colorError);
        int onSurface = MaterialColors.getColor(holder.itemView, com.google.android.material.R.attr.colorOnSurface);
        int onVariant = MaterialColors.getColor(holder.itemView, com.google.android.material.R.attr.colorOnSurfaceVariant);
        holder.title.setTextColor(attention ? errorColor : onSurface);
        holder.autostart.setTextColor(row.autostart == AutostartStatusReader.Status.DISABLED ||
                row.autostart == AutostartStatusReader.Status.PARTIAL ? errorColor : onVariant);
        holder.notifications.setTextColor(Boolean.FALSE.equals(row.notificationPermission) ? errorColor : onVariant);
        holder.list.setTextColor(onVariant);
        holder.locked.setTextColor(onVariant);

        boolean hasPrimaryBadge;
        if (attention) {
            hasPrimaryBadge = true;
            holder.badge.setVisibility(View.VISIBLE);
            holder.badge.setText(R.string.badge_needs_attention);
            holder.badge.setBackgroundTintList(ColorStateList.valueOf(
                    MaterialColors.getColor(holder.itemView, com.google.android.material.R.attr.colorErrorContainer)));
            holder.badge.setTextColor(
                    MaterialColors.getColor(holder.itemView, com.google.android.material.R.attr.colorOnErrorContainer));
        } else if (watched) {
            hasPrimaryBadge = true;
            holder.badge.setVisibility(View.VISIBLE);
            holder.badge.setText(R.string.badge_watched);
            holder.badge.setBackgroundTintList(ColorStateList.valueOf(
                    MaterialColors.getColor(holder.itemView, com.google.android.material.R.attr.colorSecondaryContainer)));
            holder.badge.setTextColor(
                    MaterialColors.getColor(holder.itemView, com.google.android.material.R.attr.colorOnSecondaryContainer));
        } else {
            hasPrimaryBadge = false;
            holder.badge.setText("");
            holder.badge.setVisibility(View.GONE);
        }

        boolean hasEvidenceBadge = evidenceLabelRes != 0;
        if (hasEvidenceBadge) {
            holder.evidenceBadge.setVisibility(View.VISIBLE);
            holder.evidenceBadge.setText(evidenceLabelRes);
            holder.evidenceBadge.setBackgroundTintList(ColorStateList.valueOf(
                    MaterialColors.getColor(holder.itemView, com.google.android.material.R.attr.colorTertiaryContainer)));
            holder.evidenceBadge.setTextColor(
                    MaterialColors.getColor(holder.itemView, com.google.android.material.R.attr.colorOnTertiaryContainer));
        } else {
            holder.evidenceBadge.setText("");
            holder.evidenceBadge.setVisibility(View.GONE);
        }

        holder.badgeRow.setVisibility(hasPrimaryBadge || hasEvidenceBadge ? View.VISIBLE : View.GONE);
    }
    final class Holder extends RecyclerView.ViewHolder {
        final ImageView icon;
        final View badgeRow;
        final TextView title, packageName, badge, evidenceBadge, fcm, autostart, list, locked, notifications;
        AppDiagnostics bound;
        Holder(View view) {
            super(view);
            icon = view.findViewById(R.id.appIcon);
            badgeRow = view.findViewById(R.id.appBadgeRow);
            title = view.findViewById(R.id.appTitle); packageName = view.findViewById(R.id.appPackage);
            badge = view.findViewById(R.id.appAttentionBadge);
            evidenceBadge = view.findViewById(R.id.appEvidenceBadge);
            fcm = view.findViewById(R.id.appFcm); autostart = view.findViewById(R.id.appAutostart);
            list = view.findViewById(R.id.appSystemList); locked = view.findViewById(R.id.appLocked);
            notifications = view.findViewById(R.id.appNotifications);
            view.setOnClickListener(v -> activity.showApp(bound));
        }
    }
}
