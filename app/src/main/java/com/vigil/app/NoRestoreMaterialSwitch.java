package com.vigil.app;

import android.content.Context;
import android.os.Parcelable;
import android.util.AttributeSet;
import android.util.SparseArray;
import com.google.android.material.materialswitch.MaterialSwitch;

/**
 * MaterialSwitch that never saves or restores checked state from View hierarchy snapshots so
 * persisted preferences remain the sole source of truth even when restoring stale bundles.
 */
public final class NoRestoreMaterialSwitch extends MaterialSwitch {
    public NoRestoreMaterialSwitch(Context context) {
        super(context);
        setSaveEnabled(false);
    }

    public NoRestoreMaterialSwitch(Context context, AttributeSet attrs) {
        super(context, attrs);
        setSaveEnabled(false);
    }

    public NoRestoreMaterialSwitch(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setSaveEnabled(false);
    }

    @Override
    protected void dispatchSaveInstanceState(SparseArray<Parcelable> container) {
        // Intentionally skip saving switch checked state into hierarchy snapshots.
    }

    @Override
    protected void dispatchRestoreInstanceState(SparseArray<Parcelable> container) {
        // Intentionally ignore any stale saved state for this switch ID.
    }
}
