package me.arshman.igenhancer.fragments;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.util.TypedValue;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.shape.ShapeAppearanceModel;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Scanner;

import me.arshman.igenhancer.R;
import me.arshman.igenhancer.mods.hollowify.HollowifyParityHooks;
import me.arshman.igenhancer.mods.hollowify.HushGramHooks;
import me.arshman.igenhancer.mods.location.LocationPickerActivity;
import me.arshman.igenhancer.mods.rex.RexDirectAndMapHooks;
import me.arshman.igenhancer.mods.rex.RexFeedAndSecurityHooks;
import me.arshman.igenhancer.ui.theme.ThemeCustomizerActivity;
import me.arshman.igenhancer.utils.backup.SettingsBackupManager;
import me.arshman.igenhancer.utils.core.CommonUtils;
import me.arshman.igenhancer.utils.core.PrefsSyncProvider;
import me.arshman.igenhancer.utils.core.SettingsManager;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.feature.FeatureManager;

public class FeaturesFragment extends Fragment {

    public static final String ARG_INITIAL_TAB = "initial_tab";
    public static final int TAB_HOLLOWIFY = 0;
    public static final int TAB_REX = 1;

    public static FeaturesFragment newInstance(int initialTab) {
        FeaturesFragment fragment = new FeaturesFragment();
        Bundle args = new Bundle();
        args.putInt(ARG_INITIAL_TAB, initialTab);
        fragment.setArguments(args);
        return fragment;
    }

    private SharedPreferences localCache;
    private View fragmentView;
    private RecyclerView recyclerFeatures;
    private FeatureAdapter adapter;
    private View headerLayout;
    private View searchBarContainer;
    private TextView tvHeaderTitle;
    private EditText etSearchFeatures;
    private ImageButton btnSearchToggle;
    private ImageButton btnMoreMenu;
    private ImageButton btnCloseSearch;
    private ImageButton btnClearSearch;
    private ImageButton btnBack;
    private View emptySearchState;
    private ExtendedFloatingActionButton fabSave;

    private ActivityResultLauncher<Uri> dirPickerLauncher;
    private ActivityResultLauncher<String[]> restoreFileLauncher;
    private ActivityResultLauncher<String> notifPermLauncher;
    private ActivityResultLauncher<Intent> locationPickerLauncher;
    private ActivityResultLauncher<Intent> themeCustomizerLauncher;
    private ActivityResultLauncher<String[]> fontPickerLauncher;
    private ActivityResultLauncher<String[]> emojiPickerLauncher;

    private String currentMenu = "main";
    private String currentSearchQuery = "";
    private boolean isSearchActive = false;

    // Master list of currently loaded items before search filtering
    private List<FeatureItem> currentUnfilteredItems = new ArrayList<>();

    // STAGING SYSTEM: Holds changes before applying (plus immediate live sync)
    private final Map<String, Boolean> stagedChanges = new HashMap<>();

    private final BroadcastReceiver prefsReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if ("me.arshman.igenhancer.ACTION_SEND_PREFS".equals(intent.getAction())) {
                Bundle bundle = intent.getExtras();
                if (bundle != null) {
                    long localTs = localCache.getLong("_ie_sync_ts", 0L);
                    long remoteTs = bundle.getLong("_ie_sync_ts", 0L);
                    // Never let older Instagram prefs wipe out toggles the user changed while IG was closed!
                    if (localTs > 0L && remoteTs < localTs) {
                        return;
                    }
                    boolean suppressPath = localCache.getBoolean("pathJustSetLocally", false);
                    SharedPreferences.Editor editor = localCache.edit();
                    if (suppressPath) editor.remove("pathJustSetLocally");
                    for (String key : bundle.keySet()) {
                        Object value = bundle.get(key);
                        if (value instanceof Boolean) {
                            editor.putBoolean(key, (Boolean) value);
                        } else if (value instanceof String) {
                            if (suppressPath && ("downloaderCustomPath".equals(key) || "downloaderCustomUri".equals(key))) {
                                continue;
                            }
                            editor.putString(key, (String) value);
                        } else if (value instanceof Integer) {
                            editor.putInt(key, (Integer) value);
                        } else if (value instanceof Long) {
                            editor.putLong(key, (Long) value);
                        } else if (value instanceof Float) {
                            editor.putFloat(key, (Float) value);
                        }
                    }
                    editor.apply();
                    if ("downloader".equals(currentMenu)) {
                        loadDownloaderMenu();
                    } else if ("quality".equals(currentMenu)) {
                        loadQualityMenu();
                    } else if (adapter != null) {
                        adapter.notifyDataSetChanged();
                    }
                }
            }
        }
    };

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        restoreFileLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
            if (uri == null) return;
            try (InputStream is = requireContext().getContentResolver().openInputStream(uri);
                 Scanner scanner = new Scanner(is, "UTF-8").useDelimiter("\\A")) {
                String json = scanner.hasNext() ? scanner.next() : "";
                SettingsBackupManager.fromJson(json);

                JSONObject root = new JSONObject(json);
                JSONObject s = root.has("settings") ? root.getJSONObject("settings") : root;
                long syncTs = System.currentTimeMillis();
                SharedPreferences.Editor editor = localCache.edit();
                editor.putLong(CommonUtils.EXTRA_SYNC_TS, syncTs);
                Iterator<String> keys = s.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    if (CommonUtils.EXTRA_SYNC_TS.equals(key) || "pathJustSetLocally".equals(key)) continue;
                    Object val = s.get(key);
                    if (val instanceof Boolean) {
                        editor.putBoolean(key, (Boolean) val);
                    } else if (val instanceof Integer) {
                        editor.putInt(key, (Integer) val);
                    } else if (val instanceof Float) {
                        editor.putFloat(key, (Float) val);
                    } else if (val instanceof Double) {
                        // Preserve float fields where applicable; SettingsBackupManager already coerced exact FeatureFlags type
                        try {
                            java.lang.reflect.Field f = FeatureFlags.class.getDeclaredField(key);
                            if (f.getType() == float.class) {
                                editor.putFloat(key, ((Double) val).floatValue());
                            } else if (f.getType() == int.class) {
                                editor.putInt(key, ((Double) val).intValue());
                            } else {
                                editor.putString(key, String.valueOf(val));
                            }
                        } catch (Throwable ignored) {
                            editor.putString(key, String.valueOf(val));
                        }
                    } else if (val instanceof Long) {
                        editor.putInt(key, ((Long) val).intValue());
                    } else if (val instanceof String) {
                        editor.putString(key, (String) val);
                    }
                }
                editor.commit();
                makeLocalCacheWorldReadable();
                SettingsManager.saveAllFlags();
                FeatureManager.refreshFeatureStatus();

                Intent restoreIntent = new Intent(CommonUtils.ACTION_RESTORE_SETTINGS);
                restoreIntent.putExtra("json_content", json);
                restoreIntent.putExtra(CommonUtils.EXTRA_SYNC_TS, syncTs);
                CommonUtils.broadcastToInstagram(requireContext(), restoreIntent);

                stagedChanges.clear();
                if (fabSave != null) fabSave.hide();
                reloadCurrentMenuOrNotify();
                Toast.makeText(requireContext(), getString(R.string.ig_toast_settings_restored), Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(requireContext(), String.valueOf(e.getMessage()), Toast.LENGTH_SHORT).show();
            }
        });

        fontPickerLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
            if (uri != null) handlePickedFontOrEmoji(uri, false);
        });

        emojiPickerLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
            if (uri != null) handlePickedFontOrEmoji(uri, true);
        });

        notifPermLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(), granted -> {});

        locationPickerLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    if (result == null || result.getData() == null) return;
                    Intent data = result.getData();
                    double lat = data.getDoubleExtra(LocationPickerActivity.RESULT_LAT, 0.0);
                    double lng = data.getDoubleExtra(LocationPickerActivity.RESULT_LNG, 0.0);
                    saveAndBroadcastString("spoofLat", String.valueOf(lat));
                    saveAndBroadcastString("spoofLng", String.valueOf(lng));
                    if ("lock_privacy".equals(currentMenu)) loadLockAndPrivacyMenu();
                });

        themeCustomizerLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    if ("appearance".equals(currentMenu)) loadAppearanceMenu();
                });

        dirPickerLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
            if (uri != null) {
                final int takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                requireContext().getContentResolver().takePersistableUriPermission(uri, takeFlags);

                String uriString = uri.toString();
                String path = uri.getPath();

                if (path != null) {
                    path = path.replace("/tree/primary:", "/storage/emulated/0/");
                    path = path.replace("/document/primary:", "/storage/emulated/0/");
                } else {
                    path = uriString;
                }

                SharedPreferences.Editor editor = localCache.edit();
                editor.putBoolean("pathJustSetLocally", true);
                editor.putString("downloaderCustomUri", uriString);
                editor.putString("downloaderCustomPath", path);
                editor.commit();
                makeLocalCacheWorldReadable();

                sendStringBroadcast("downloaderCustomUri", uriString);
                sendStringBroadcast("downloaderCustomPath", path);

                Toast.makeText(requireContext(), getString(R.string.ig_toast_download_folder_updated), Toast.LENGTH_SHORT).show();

                if ("downloader".equals(currentMenu)) {
                    loadDownloaderMenu();
                }
            }
        });
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        fragmentView = inflater.inflate(R.layout.fragment_features, container, false);
        localCache = requireContext().getSharedPreferences("instaeclipse_cache", Context.MODE_PRIVATE);
        SettingsManager.init(requireContext());

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(requireContext(),
                    android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                notifPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS);
            }
        }

        recyclerFeatures = fragmentView.findViewById(R.id.recycler_features);
        recyclerFeatures.setLayoutManager(new LinearLayoutManager(requireContext()));
        recyclerFeatures.setItemAnimator(null);
        recyclerFeatures.setHasFixedSize(true);
        recyclerFeatures.setItemViewCacheSize(24);
        adapter = new FeatureAdapter(requireContext());
        recyclerFeatures.setAdapter(adapter);

        headerLayout = fragmentView.findViewById(R.id.header_layout);
        searchBarContainer = fragmentView.findViewById(R.id.search_bar_container);
        tvHeaderTitle = fragmentView.findViewById(R.id.tv_header_title);
        etSearchFeatures = fragmentView.findViewById(R.id.et_search_features);
        btnSearchToggle = fragmentView.findViewById(R.id.btn_search_toggle);
        btnMoreMenu = fragmentView.findViewById(R.id.btn_more_menu);
        btnCloseSearch = fragmentView.findViewById(R.id.btn_close_search);
        btnClearSearch = fragmentView.findViewById(R.id.btn_clear_search);
        btnBack = fragmentView.findViewById(R.id.btn_back);
        emptySearchState = fragmentView.findViewById(R.id.empty_search_state);
        fabSave = fragmentView.findViewById(R.id.fab_save);

        // Wire expandable top-bar search & 3-dot overflow menu
        btnSearchToggle.setOnClickListener(v -> openSearchBar());
        btnCloseSearch.setOnClickListener(v -> closeSearchBar());
        btnMoreMenu.setOnClickListener(this::showOverflowMenu);

        // Wire Live Search Bar
        etSearchFeatures.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                currentSearchQuery = s != null ? s.toString().trim() : "";
                btnClearSearch.setVisibility(currentSearchQuery.isEmpty() ? View.GONE : View.VISIBLE);
                applySearchFilter();
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });

        btnClearSearch.setOnClickListener(v -> etSearchFeatures.setText(""));
        btnBack.setOnClickListener(v -> handleBackPress());
        fabSave.setOnClickListener(v -> commitStagedChanges());

        loadMainMenu();
        return fragmentView;
    }

    public void returnToRootIfNeeded() {
        if (isSearchActive) {
            closeSearchBar();
        }
        if (!"main".equals(currentMenu)) {
            loadMainMenu();
        } else if (recyclerFeatures != null) {
            recyclerFeatures.smoothScrollToPosition(0);
        }
    }

    public boolean handleBackPress() {
        if (isSearchActive) {
            closeSearchBar();
            return true;
        }
        if ("qt".equals(currentMenu)) {
            loadGhostMenu();
            return true;
        }
        if (!"main".equals(currentMenu)) {
            loadMainMenu();
            return true;
        }
        return false;
    }

    private void openSearchBar() {
        isSearchActive = true;
        if (headerLayout != null) headerLayout.setVisibility(View.GONE);
        if (searchBarContainer != null) searchBarContainer.setVisibility(View.VISIBLE);
        if (etSearchFeatures != null) {
            etSearchFeatures.requestFocus();
            InputMethodManager imm = (InputMethodManager) requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(etSearchFeatures, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void closeSearchBar() {
        isSearchActive = false;
        if (etSearchFeatures != null) {
            etSearchFeatures.setText("");
            etSearchFeatures.clearFocus();
            InputMethodManager imm = (InputMethodManager) requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(etSearchFeatures.getWindowToken(), 0);
        }
        if (searchBarContainer != null) searchBarContainer.setVisibility(View.GONE);
        if (headerLayout != null) headerLayout.setVisibility(View.VISIBLE);
    }

    private void showOverflowMenu(View anchor) {
        View popupView = LayoutInflater.from(requireContext()).inflate(R.layout.popup_features_menu, null);
        PopupWindow popupWindow = new PopupWindow(
                popupView,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                true
        );
        popupWindow.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popupWindow.setElevation(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 12f, getResources().getDisplayMetrics()));
        popupWindow.setOutsideTouchable(true);

        popupView.findViewById(R.id.menu_export).setOnClickListener(v -> {
            popupWindow.dismiss();
            backupSettings();
        });
        popupView.findViewById(R.id.menu_import).setOnClickListener(v -> {
            popupWindow.dismiss();
            restoreSettings();
        });
        popupView.findViewById(R.id.menu_reset).setOnClickListener(v -> {
            popupWindow.dismiss();
            confirmAndResetSettings();
        });

        int xOff = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, -138f, getResources().getDisplayMetrics());
        int yOff = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 4f, getResources().getDisplayMetrics());
        popupWindow.showAsDropDown(anchor, xOff, yOff, Gravity.END);
    }

    private void confirmAndResetSettings() {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Reset All Features?")
                .setMessage("This will turn off all feature toggles and restore default IgEnhancer settings.")
                .setPositiveButton("Reset", (dialog, which) -> resetAllSettings())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void resetAllSettings() {
        long syncTs = System.currentTimeMillis();
        FeatureFlags.resetAllToDefaults();

        try {
            new File(requireContext().getFilesDir(), PrefsSyncProvider.FILE_CUSTOM_FONT).delete();
            new File(requireContext().getFilesDir(), PrefsSyncProvider.FILE_CUSTOM_EMOJI).delete();
        } catch (Throwable ignored) {}

        SharedPreferences.Editor editor = localCache.edit();
        editor.clear();
        editor.putLong(CommonUtils.EXTRA_SYNC_TS, syncTs);
        for (Map.Entry<String, Object> entry : FeatureFlags.getDefaultValuesSnapshot().entrySet()) {
            String name = entry.getKey();
            Object defVal = entry.getValue();
            if (defVal instanceof Boolean) {
                editor.putBoolean(name, (Boolean) defVal);
            } else if (defVal instanceof Integer) {
                editor.putInt(name, (Integer) defVal);
            } else if (defVal instanceof Float) {
                editor.putFloat(name, (Float) defVal);
            } else if (defVal instanceof Double) {
                editor.putString(name, String.valueOf(defVal));
            } else if (defVal instanceof String) {
                editor.putString(name, (String) defVal);
            }
        }
        editor.commit();
        makeLocalCacheWorldReadable();
        SettingsManager.saveAllFlags();
        FeatureManager.refreshFeatureStatus();

        try {
            Intent restoreIntent = new Intent(CommonUtils.ACTION_RESTORE_SETTINGS);
            restoreIntent.putExtra("json_content", SettingsBackupManager.toJson());
            restoreIntent.putExtra(CommonUtils.EXTRA_SYNC_TS, syncTs);
            CommonUtils.broadcastToInstagram(requireContext(), restoreIntent);
        } catch (Throwable ignored) {}

        stagedChanges.clear();
        if (fabSave != null) fabSave.hide();
        reloadCurrentMenuOrNotify();
        Toast.makeText(requireContext(), "All settings reset to defaults", Toast.LENGTH_SHORT).show();
    }

    private void reloadCurrentMenuOrNotify() {
        if ("appearance".equals(currentMenu)) {
            loadAppearanceMenu();
        } else if ("downloader".equals(currentMenu)) {
            loadDownloaderMenu();
        } else if ("quality".equals(currentMenu)) {
            loadQualityMenu();
        } else if ("lock_privacy".equals(currentMenu)) {
            loadLockAndPrivacyMenu();
        } else if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    // =========================================================
    // MENU DATA MODEL & ADAPTER
    // =========================================================

    public static class FeatureItem {
        public static final int TYPE_HEADER = 0;
        public static final int TYPE_SWITCH = 1;
        public static final int TYPE_CLICKABLE = 2;
        public static final int TYPE_MASTER_SWITCH = 3;
        public static final int TYPE_SPACER = 4;

        public int type;
        public String title;
        public String subtitle;
        public String badge;
        public String valueChip;
        public String prefKey;
        public Runnable onClick;
        public int textColor;
        public int iconRes;
        public int accentColor;
        public boolean isExtreme;
        public List<String> childKeys;
        public String dependsOn;
        public String cascadeOffKey;
        public List<String> requiresAnyOf;
        public String disabledWhenTrue;

        public int segmentPosition;
        public int segmentSize;

        public FeatureItem copyWithSegment(int pos, int size) {
            FeatureItem c = new FeatureItem();
            c.type = this.type;
            c.title = this.title;
            c.subtitle = this.subtitle;
            c.badge = this.badge;
            c.valueChip = this.valueChip;
            c.prefKey = this.prefKey;
            c.onClick = this.onClick;
            c.textColor = this.textColor;
            c.iconRes = this.iconRes;
            c.accentColor = this.accentColor;
            c.isExtreme = this.isExtreme;
            c.childKeys = this.childKeys;
            c.dependsOn = this.dependsOn;
            c.cascadeOffKey = this.cascadeOffKey;
            c.requiresAnyOf = this.requiresAnyOf;
            c.disabledWhenTrue = this.disabledWhenTrue;
            c.segmentPosition = pos;
            c.segmentSize = size;
            return c;
        }
    }

    static class HeaderViewHolder extends RecyclerView.ViewHolder {
        TextView tvHeader;
        HeaderViewHolder(View v) {
            super(v);
            tvHeader = v.findViewById(R.id.tv_header);
        }
    }

    static class ItemViewHolder extends RecyclerView.ViewHolder {
        TextView tvTitle;
        TextView tvSubtitle;
        View metaChipsRow;
        TextView tvValueChip;
        ImageView ivIcon;
        MaterialSwitch swToggle;
        MaterialCardView cardView;
        ItemViewHolder(View v) {
            super(v);
            tvTitle = v.findViewById(R.id.tv_title);
            tvSubtitle = v.findViewById(R.id.tv_subtitle);
            metaChipsRow = v.findViewById(R.id.meta_chips_row);
            tvValueChip = v.findViewById(R.id.tv_value_chip);
            ivIcon = v.findViewById(R.id.iv_icon);
            swToggle = v.findViewById(R.id.sw_toggle);
            cardView = (MaterialCardView) v;
        }
    }

    private class FeatureAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        List<FeatureItem> items = new ArrayList<>();
        private final int colorPrimary;
        private final int colorPrimaryContainer;
        private final int colorOnPrimaryContainer;
        private final int colorSurfaceLow;
        private final int colorOnSurface;
        private final int colorRexAccent;
        private final int colorError;

        FeatureAdapter(Context context) {
            colorPrimary = ContextCompat.getColor(context, R.color.ie_primary);
            colorPrimaryContainer = ContextCompat.getColor(context, R.color.ie_primary_container);
            colorOnPrimaryContainer = ContextCompat.getColor(context, R.color.ie_on_primary_container);
            colorSurfaceLow = ContextCompat.getColor(context, R.color.ie_surface_low);
            colorOnSurface = ContextCompat.getColor(context, R.color.ie_on_surface);
            colorRexAccent = ContextCompat.getColor(context, R.color.ie_rex_accent);
            colorError = ContextCompat.getColor(context, R.color.ie_error);
        }

        public void setItems(List<FeatureItem> items) {
            this.items = items;
            notifyDataSetChanged();
        }

        @Override
        public int getItemViewType(int position) {
            int type = items.get(position).type;
            if (type == FeatureItem.TYPE_HEADER) return 0;
            if (type == FeatureItem.TYPE_SPACER)  return 2;
            return 1;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            if (viewType == 0) {
                View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_feature_header, parent, false);
                return new HeaderViewHolder(v);
            } else if (viewType == 2) {
                View v = new View(parent.getContext());
                v.setLayoutParams(new RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 4f, parent.getResources().getDisplayMetrics())
                ));
                return new RecyclerView.ViewHolder(v) {};
            } else {
                View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_feature, parent, false);
                return new ItemViewHolder(v);
            }
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            FeatureItem item = items.get(position);

            if (item.type == FeatureItem.TYPE_SPACER) return;

            if (holder instanceof HeaderViewHolder) {
                ((HeaderViewHolder) holder).tvHeader.setText(item.title);
            } else if (holder instanceof ItemViewHolder) {
                ItemViewHolder itemHolder = (ItemViewHolder) holder;

                itemHolder.tvTitle.setText(item.title);
                boolean isCategoryCard = item.type == FeatureItem.TYPE_CLICKABLE;
                itemHolder.tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, isCategoryCard ? 14.5f : 13.5f);
                bindIcon(itemHolder.ivIcon, item.iconRes, item.accentColor);

                if (itemHolder.tvSubtitle != null) {
                    if (item.subtitle != null && !item.subtitle.isEmpty()) {
                        itemHolder.tvSubtitle.setText(item.subtitle);
                        itemHolder.tvSubtitle.setVisibility(View.VISIBLE);
                    } else {
                        itemHolder.tvSubtitle.setVisibility(View.GONE);
                    }
                }

                boolean hasValue = item.valueChip != null && !item.valueChip.isEmpty();
                if (itemHolder.metaChipsRow != null) {
                    itemHolder.metaChipsRow.setVisibility(hasValue ? View.VISIBLE : View.GONE);
                }
                if (itemHolder.tvValueChip != null) {
                    if (hasValue) {
                        itemHolder.tvValueChip.setText("⚙ " + item.valueChip);
                        itemHolder.tvValueChip.setVisibility(View.VISIBLE);
                    } else {
                        itemHolder.tvValueChip.setVisibility(View.GONE);
                    }
                }

                boolean isMaster = item.type == FeatureItem.TYPE_MASTER_SWITCH;
                if (isMaster) {
                    itemHolder.cardView.setCardBackgroundColor(colorPrimaryContainer);
                    itemHolder.tvTitle.setTextColor(colorOnPrimaryContainer);
                } else {
                    itemHolder.cardView.setCardBackgroundColor(colorSurfaceLow);
                    itemHolder.tvTitle.setTextColor(item.textColor != 0 ? item.textColor : colorOnSurface);
                }

                boolean switchEnabled = true;
                if (item.requiresAnyOf != null) {
                    switchEnabled = false;
                    for (String k : item.requiresAnyOf) {
                        if (getCurrentState(k)) { switchEnabled = true; break; }
                    }
                }
                if (item.disabledWhenTrue != null && getCurrentState(item.disabledWhenTrue)) {
                    switchEnabled = false;
                }
                itemHolder.itemView.setEnabled(switchEnabled);
                itemHolder.swToggle.setEnabled(switchEnabled);
                itemHolder.itemView.setAlpha(switchEnabled ? 1f : 0.42f);

                itemHolder.swToggle.setOnCheckedChangeListener(null);
                itemHolder.itemView.setOnClickListener(null);

                if (item.type == FeatureItem.TYPE_CLICKABLE) {
                    itemHolder.swToggle.setVisibility(View.GONE);
                    itemHolder.itemView.setOnClickListener(v -> {
                        if (item.onClick != null) item.onClick.run();
                    });
                } else {
                    itemHolder.swToggle.setVisibility(View.VISIBLE);
                    itemHolder.itemView.setOnClickListener(v -> {
                        if (item.onClick != null) {
                            item.onClick.run();
                        } else {
                            itemHolder.swToggle.toggle();
                        }
                    });

                    boolean isChecked = false;
                    if (item.type == FeatureItem.TYPE_MASTER_SWITCH) {
                        isChecked = true;
                        for (String key : item.childKeys) {
                            if (!getCurrentState(key)) {
                                isChecked = false;
                                break;
                            }
                        }
                    } else if (item.prefKey != null) {
                        isChecked = getCurrentState(item.prefKey);
                    }
                    itemHolder.swToggle.setChecked(isChecked);

                    itemHolder.swToggle.setOnCheckedChangeListener((btn, checked) -> {
                        if (item.isExtreme && checked) {
                            new AlertDialog.Builder(itemHolder.itemView.getContext())
                                    .setTitle(getString(R.string.ig_dialog_distraction_extreme_title))
                                    .setMessage(getString(R.string.ig_dialog_distraction_extreme_message))
                                    .setPositiveButton(getString(R.string.ig_dialog_yes), (dialog, which) -> {
                                        stageChange(item.prefKey, true);
                                        stageChange("isDistractionFree", true);
                                        updateMasterSwitches();
                                        refreshConditionalItems();
                                    })
                                    .setNegativeButton(getString(R.string.ig_dialog_cancel), (dialog, which) -> {
                                        itemHolder.swToggle.setChecked(false);
                                    })
                                    .show();
                            return;
                        }

                        if (item.type == FeatureItem.TYPE_MASTER_SWITCH) {
                            for (String key : item.childKeys) {
                                stageChange(key, checked);
                            }
                            for (int i = 0; i < items.size(); i++) {
                                if (items.get(i).type == FeatureItem.TYPE_SWITCH) {
                                    notifyItemChanged(i);
                                }
                            }
                            refreshConditionalItems();
                        } else if (item.prefKey != null) {
                            stageChange(item.prefKey, checked);
                            if (checked && item.dependsOn != null) {
                                stageChange(item.dependsOn, true);
                                refreshRowByKey(item.dependsOn);
                            }
                            if (!checked && item.cascadeOffKey != null) {
                                stageChange(item.cascadeOffKey, false);
                                refreshRowByKey(item.cascadeOffKey);
                            }
                            updateMasterSwitches();
                            refreshConditionalItems();
                        }
                    });
                }
            }
        }

        private void refreshRowByKey(String prefKey) {
            for (int i = 0; i < items.size(); i++) {
                if (prefKey.equals(items.get(i).prefKey)) {
                    notifyItemChanged(i);
                    break;
                }
            }
        }

        void refreshConditionalItems() {
            for (int i = 0; i < items.size(); i++) {
                FeatureItem fi = items.get(i);
                if (fi.requiresAnyOf != null || fi.disabledWhenTrue != null) {
                    notifyItemChanged(i);
                }
            }
        }

        private void updateMasterSwitches() {
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).type == FeatureItem.TYPE_MASTER_SWITCH) {
                    notifyItemChanged(i);
                }
            }
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        private void bindIcon(ImageView iconView, int iconRes, int accentColor) {
            if (iconRes == 0) {
                iconView.setVisibility(View.GONE);
                return;
            }
            iconView.setVisibility(View.VISIBLE);
            int tint = (accentColor == 0xFFFF453A || accentColor == 0xFFFF5A6E)
                    ? colorError
                    : (accentColor != 0 ? accentColor : colorPrimary);
            iconView.setImageResource(iconRes);
            iconView.setColorFilter(tint, android.graphics.PorterDuff.Mode.SRC_IN);
        }
    }

    // =========================================================
    // MENU BUILDING & LIVE SEARCH FILTERING
    // =========================================================

    private void showMenu(String title, List<Object> definitions) {
        tvHeaderTitle.setText(title);
        boolean isRoot = getString(R.string.features).equals(title);
        btnBack.setVisibility(isRoot ? View.GONE : View.VISIBLE);

        List<FeatureItem> displayList = new ArrayList<>();
        for (int di = 0; di < definitions.size(); di++) {
            Object def = definitions.get(di);
            if (def instanceof String) {
                FeatureItem header = new FeatureItem();
                header.type = FeatureItem.TYPE_HEADER;
                header.title = (String) def;
                displayList.add(header);
            } else if (def instanceof List) {
                @SuppressWarnings("unchecked")
                List<FeatureItem> group = (List<FeatureItem>) def;
                for (int i = 0; i < group.size(); i++) {
                    FeatureItem item = group.get(i);
                    item.segmentPosition = i;
                    item.segmentSize = group.size();
                    displayList.add(item);
                }
                if (di < definitions.size() - 1) {
                    FeatureItem spacer = new FeatureItem();
                    spacer.type = FeatureItem.TYPE_SPACER;
                    displayList.add(spacer);
                }
            }
        }

        currentUnfilteredItems = displayList;

        recyclerFeatures.animate().cancel();
        recyclerFeatures.setAlpha(0.25f);
        recyclerFeatures.setTranslationY(0f);

        applySearchFilter();
        recyclerFeatures.scrollToPosition(0);

        recyclerFeatures.animate()
                .alpha(1f)
                .setDuration(150)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }

    private void applySearchFilter() {
        if (adapter == null) return;
        if (currentSearchQuery == null || currentSearchQuery.isEmpty()) {
            adapter.setItems(currentUnfilteredItems);
            if (emptySearchState != null) emptySearchState.setVisibility(View.GONE);
            recyclerFeatures.setVisibility(View.VISIBLE);
            return;
        }
        String q = currentSearchQuery.toLowerCase(Locale.US);
        List<FeatureItem> rawMatches = new ArrayList<>();
        for (FeatureItem item : currentUnfilteredItems) {
            if (item.type == FeatureItem.TYPE_HEADER || item.type == FeatureItem.TYPE_SPACER
                    || item.type == FeatureItem.TYPE_MASTER_SWITCH) {
                continue;
            }
            boolean match = (item.title != null && item.title.toLowerCase(Locale.US).contains(q))
                    || (item.subtitle != null && item.subtitle.toLowerCase(Locale.US).contains(q))
                    || (item.badge != null && item.badge.toLowerCase(Locale.US).contains(q))
                    || (item.prefKey != null && item.prefKey.toLowerCase(Locale.US).contains(q));
            if (match) {
                rawMatches.add(item);
            }
        }
        // Build clean segmented copies WITHOUT mutating currentUnfilteredItems!
        List<FeatureItem> filtered = new ArrayList<>(rawMatches.size());
        for (int i = 0; i < rawMatches.size(); i++) {
            filtered.add(rawMatches.get(i).copyWithSegment(i, rawMatches.size()));
        }
        adapter.setItems(filtered);
        boolean isEmpty = filtered.isEmpty();
        if (emptySearchState != null) {
            emptySearchState.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        }
        recyclerFeatures.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
    }

    private FeatureItem createNav(int iconRes, String accentHex, String title, Runnable navAction) {
        FeatureItem item = new FeatureItem();
        item.type = FeatureItem.TYPE_CLICKABLE;
        item.title = title;
        item.iconRes = iconRes;
        item.accentColor = Color.parseColor(accentHex);
        item.onClick = navAction;
        return item;
    }

    private FeatureItem createNav(int iconRes, String accentHex, String title, String subtitle, String badge, Runnable navAction) {
        FeatureItem item = createNav(iconRes, accentHex, title, navAction);
        item.subtitle = subtitle;
        item.badge = badge;
        return item;
    }

    private FeatureItem createClickable(int iconRes, String accentHex, String title, Runnable onClick) {
        FeatureItem item = new FeatureItem();
        item.type = FeatureItem.TYPE_CLICKABLE;
        item.title = title;
        item.textColor = Color.parseColor(accentHex);
        item.iconRes = iconRes;
        item.accentColor = Color.parseColor(accentHex);
        item.onClick = onClick;
        return item;
    }

    private FeatureItem createClickableCard(int iconRes, String accentHex, String title, String subtitle,
                                            String badge, String valueChip, Runnable onClick) {
        FeatureItem item = new FeatureItem();
        item.type = FeatureItem.TYPE_CLICKABLE;
        item.title = title;
        item.subtitle = subtitle;
        item.badge = badge;
        item.valueChip = valueChip;
        item.iconRes = iconRes;
        item.accentColor = Color.parseColor(accentHex);
        item.onClick = onClick;
        return item;
    }

    private FeatureItem createSwitch(int iconRes, String accentHex, String title, String prefKey) {
        FeatureItem item = new FeatureItem();
        item.type = FeatureItem.TYPE_SWITCH;
        item.title = title;
        item.prefKey = prefKey;
        item.iconRes = iconRes;
        item.accentColor = Color.parseColor(accentHex);
        return item;
    }

    private FeatureItem createHollowifySwitch(int iconRes, String accentHex, String title, String subtitle,
                                              String badge, String prefKey) {
        FeatureItem item = createSwitch(iconRes, accentHex, title, prefKey);
        item.subtitle = subtitle;
        item.badge = badge;
        return item;
    }

    private FeatureItem createHollowifySwitchWithConfig(int iconRes, String accentHex, String title, String subtitle,
                                                        String badge, String valueChip, String prefKey, Runnable onConfigTap) {
        FeatureItem item = createHollowifySwitch(iconRes, accentHex, title, subtitle, badge, prefKey);
        item.valueChip = valueChip;
        item.onClick = onConfigTap;
        return item;
    }

    private FeatureItem createSwitchWithDependency(int iconRes, String accentHex, String title, String prefKey, String dependsOn) {
        FeatureItem item = createSwitch(iconRes, accentHex, title, prefKey);
        item.dependsOn = dependsOn;
        return item;
    }

    private FeatureItem createSwitchWithCascadeOff(int iconRes, String accentHex, String title, String prefKey, String cascadeOffKey) {
        FeatureItem item = createSwitch(iconRes, accentHex, title, prefKey);
        item.cascadeOffKey = cascadeOffKey;
        return item;
    }

    private FeatureItem createMasterSwitch(String title, List<String> childKeys) {
        FeatureItem item = new FeatureItem();
        item.type = FeatureItem.TYPE_MASTER_SWITCH;
        item.title = title;
        item.childKeys = childKeys;
        return item;
    }

    // =========================================================
    // UNIFIED FEATURES ROOT MENU (11 CLEAN CATEGORIES)
    // =========================================================

    private void loadMainMenu() {
        List<Object> defs = new ArrayList<>();
        final String ROSE   = "#E1306C";
        final String VIOLET = "#A855F7";
        final String AMBER  = "#F58529";
        final String TEAL   = "#2DD4BF";

        defs.add(Arrays.asList(
                createNav(R.drawable.ic_eye_off, VIOLET, "Ghost Mode",
                        "Seen receipts, typing, screenshots, view-once, presence & call guard", null, this::loadGhostMenu),
                createNav(R.drawable.ic_chat, ROSE, "Messaging",
                        "Mass unsend, edit history, scheduled DMs, chat peek, files & Notes", null, this::loadMessagingMenu),
                createNav(R.drawable.ic_block, AMBER, "Feed & Ads",
                        "Ad blocker, clean feed, Threads, Meta AI, tracking & external links", null, this::loadFeedAndAdsMenu),
                createNav(R.drawable.ic_shield, VIOLET, "Distraction Free",
                        "Hide Stories, Feed, Reels, Explore, Comments & Extreme Mode", null, this::loadDistractionMenu),
                createNav(R.drawable.ic_story_ring, ROSE, "Stories & Reels",
                        "Auto-swipe, loop, sound, seekbars, background play, PiP & reactions", null, this::loadStoriesAndReelsMenu),
                createNav(R.drawable.ic_download, AMBER, "Downloader",
                        "Posts, stories, batch reels, profiles, voice notes, audio & Instants", null, this::loadDownloaderMenu),
                createNav(R.drawable.ic_movie, TEAL, "Media Quality",
                        "Reels resolution, 1440p/bitrate upload, 32-bit photos, AV1 & anti-HDR", null, this::loadQualityMenu),
                createNav(R.drawable.ic_palette, ROSE, "Appearance",
                        "Theme, AMOLED black, fonts, nav tabs, menus, animations & dates", null, this::loadAppearanceMenu),
                createNav(R.drawable.ic_tune, AMBER, "Miscellaneous",
                        "Copy bio/caption/comments, photo zoom, Follows You & confirm guards", null, this::loadMiscMenu),
                createNav(R.drawable.ic_shield, VIOLET, "Lock & Privacy",
                        "App & DM passcode, biometric lock, hidden chats, panic & GPS spoof", null, this::loadLockAndPrivacyMenu),
                createNav(R.drawable.ic_code, TEAL, "Developer",
                        "Dev options, config import/export, Local IG+, traffic & diagnostics", null, this::loadDevMenu)
        ));

        showMenu(getString(R.string.features), defs);
        currentMenu = "main";
    }

    // ── 2. Messaging ─────────────────────────────────────────────────────────

    private void loadMessagingMenu() {
        List<Object> defs = new ArrayList<>();
        final String C = "#E1306C";
        int unsendSec = localCache.getInt("rexAutoUnsendAfterSeenSec", FeatureFlags.rexAutoUnsendAfterSeenSec);

        defs.add("UNSEND & MESSAGE HISTORY");
        defs.add(Arrays.asList(
                createHollowifySwitch(R.drawable.ic_delete, C,
                        "Mass Unsend All Messages",
                        "Tap the DM header action icon to mass-unsend loaded chat messages safely",
                        null, "rexMassUnsendAll"),
                createHollowifySwitchWithConfig(R.drawable.ic_timer, C,
                        "Auto-Unsend After Seen",
                        "Automatically deletes sent messages after seen receipt arrives (tap for delay)",
                        null, unsendSec + "s", "rexAutoUnsendAfterSeen", this::pickRexAutoUnsendDelay),
                createHollowifySwitch(R.drawable.ic_restart, C,
                        "Auto-Unsend On Chat Exit",
                        "Unsends messages sent during the current session when you leave the chat",
                        null, "rexAutoUnsendOnExit"),
                createHollowifySwitchWithConfig(R.drawable.ic_chat, C,
                        "DM Edit History Tracker",
                        "Keeps previous versions of edited Direct messages (tap to view log)",
                        null, "View Log", "rexDmEditHistoryViewer",
                        () -> requestInstagramModuleData("edit_history", "DM Edit History")),
                createHollowifySwitchWithConfig(R.drawable.ic_timer, C,
                        "Scheduled DM Messages",
                        "Schedule DMs for current, selected, or all loaded inbox chats",
                        null, "View Queue", "rexScheduledDmMessages",
                        () -> requestInstagramModuleData("scheduled_dms", "Scheduled DM Queue")),
                createHollowifySwitch(R.drawable.ic_save, C,
                        "Local DM Pins & Chat Exporter",
                        "Pin messages locally and export loaded chat history to JSON",
                        null, "rexLocalPinsAndChatExporter")
        ));

        defs.add("CHAT CONTROLS & UPLOADS");
        defs.add(Arrays.asList(
                createHollowifySwitch(R.drawable.ic_chat, C,
                        "Direct Chat Preview (Peek)",
                        "Long-press any DM thread in your inbox to peek at messages without opening",
                        null, "hushChatPreview"),
                createHollowifySwitch(R.drawable.ic_chat, C,
                        "Prevent DM List Autoscroll",
                        "Stops new incoming messages from jumping you to the bottom while reading",
                        null, "preventDmMessageListAutoscroll"),
                createHollowifySwitch(R.drawable.ic_notification, C,
                        "Auto-Send Messages Silently",
                        "Sends outgoing Direct messages silently without notification sound",
                        null, "rexAutoSendSilently"),
                createHollowifySwitch(R.drawable.ic_eye_off, C,
                        "Bypass DM Nudity Blur",
                        "Removes on-device privacy blur overlays on incoming DM photos",
                        null, "rexBypassDmNudityBlur"),
                createHollowifySwitch(R.drawable.ic_content_copy, C,
                        "DM Quick Copy on Long-Press",
                        "Copies Direct message text cleanly to clipboard on long-press",
                        null, "enableDmContextMenuOptions"),
                createHollowifySwitch(R.drawable.ic_upload, C,
                        "DM Any File Upload (*/*)",
                        "Allows selecting any file type in the Direct file picker",
                        null, "enableDmAnyFileUpload"),
                createHollowifySwitch(R.drawable.ic_upload, C,
                        "Send Audio File as Voice Note",
                        "Long-press the DM mic button to send a local audio file as a voice note",
                        null, "rexVoiceNoteAudioFileUpload")
        ));

        defs.add("INBOX & NOTES");
        defs.add(Arrays.asList(
                createHollowifySwitch(R.drawable.ic_chat, C,
                        "Hide Account Suggestions in DM Inbox",
                        "Removes suggested account carousels from the Direct inbox",
                        null, "hideSuggestionsInDm"),
                createHollowifySwitch(R.drawable.ic_eye_off, C,
                        "Hide Inbox Notes Tray",
                        "Hides the Notes row at the top of the Direct inbox",
                        null, "rexHideInboxNotesTray"),
                createHollowifySwitch(R.drawable.ic_chat, C,
                        "Multi-Line & Styled Notes Composer",
                        "Enables multi-line text and Unicode font styles when writing Notes",
                        null, "rexMultiLineStyledNotes")
        ));

        showMenu("Messaging", defs);
        currentMenu = "messaging";
    }

    // ── 3. Feed & Ads ────────────────────────────────────────────────────────

    private void loadFeedAndAdsMenu() {
        List<Object> defs = new ArrayList<>();
        final String C = "#E1306C";
        String shareDomain = localCache.getString("customShareDomain", FeatureFlags.customShareDomain);

        defs.add("CLEAN FEED");
        defs.add(Arrays.asList(
                createSwitch(R.drawable.ic_sparkle, C, getString(R.string.ig_dialog_clean_feed_hide_suggested), "hideSuggestionsInFeed"),
                createHollowifySwitch(R.drawable.ic_eye_off, C,
                        "Hide \"Suggested for you\" Feed Cards",
                        "Removes recommended \"Suggested for you\" headers in the home feed",
                        null, "hideSuggestedForYouInFeed"),
                createSwitch(R.drawable.ic_sparkle, C, getString(R.string.ig_dialog_clean_feed_hide_threads), "hideThreadsSuggestions"),
                createHollowifySwitch(R.drawable.ic_shield, C,
                        getString(R.string.ig_dialog_clean_feed_hide_paid_partnerships),
                        "Hides Paid Partnership and sponsored creator posts in Feed and Reels",
                        null, "hidePaidPartnerships"),
                createHollowifySwitch(R.drawable.ic_sparkle, C,
                        "Hide Plus / Meta Verified Upsells",
                        "Removes Instagram+ and Meta Verified upgrade prompts",
                        null, "hushHidePlusUpsells"),
                createSwitch(R.drawable.ic_sparkle, C, getString(R.string.ig_dialog_misc_remove_meta_ai), "removeMetaAI")
        ));

        defs.add("ADS, ANALYTICS & LINKS");
        defs.add(Arrays.asList(
                createMasterSwitch(getString(R.string.ig_dialog_enable_disable_all), Arrays.asList(
                        "isAdBlockEnabled", "isAnalyticsBlocked", "disableTrackingLinks",
                        "stripShareTrackingParameters", "openLinksExternally", "doNotSaveRecentSearches"
                )),
                createSwitch(R.drawable.ic_shield, C, getString(R.string.ig_dialog_ad_block_ads), "isAdBlockEnabled"),
                createSwitch(R.drawable.ic_shield, C, getString(R.string.ig_dialog_ad_block_analytics), "isAnalyticsBlocked"),
                createSwitch(R.drawable.ic_link, C, getString(R.string.ig_dialog_ad_disable_tracking), "disableTrackingLinks"),
                createHollowifySwitch(R.drawable.ic_link, C,
                        "Strip Share Tracking Parameters",
                        "Removes ?igsh=, utm_*, fbclid and share_id tokens from copied & shared links",
                        null, "stripShareTrackingParameters"),
                createHollowifySwitchWithConfig(R.drawable.ic_link, C,
                        "Replace Shared Link Domain",
                        "Rewrites instagram.com links for rich embeds (tap to edit domain)",
                        null, shareDomain, "replaceShareLinkDomain", this::editCustomShareDomainDialog),
                createHollowifySwitch(R.drawable.ic_link, C,
                        "Open External Links Directly",
                        "Opens links in your system browser instead of Instagram's in-app browser",
                        null, "openLinksExternally"),
                createHollowifySwitch(R.drawable.ic_search, C,
                        "Do Not Save Recent Searches",
                        "Stops Instagram from recording your search history",
                        null, "doNotSaveRecentSearches")
        ));

        showMenu("Feed & Ads", defs);
        currentMenu = "feed_ads";
    }

    // ── 5. Stories & Reels ───────────────────────────────────────────────────

    private void loadStoriesAndReelsMenu() {
        List<Object> defs = new ArrayList<>();
        final String C = "#E1306C";

        defs.add("PLAYBACK & CONTROLS");
        defs.add(Arrays.asList(
                createSwitch(R.drawable.ic_story_ring, C, getString(R.string.ig_dialog_misc_disable_story_autoswipe), "disableStoryFlipping"),
                createHollowifySwitch(R.drawable.ic_story_ring, C,
                        "Loop Current Story",
                        "Repeats the current story continuously instead of auto-advancing",
                        null, "hushLoopStories"),
                createHollowifySwitch(R.drawable.ic_story_ring, C,
                        "Stories Start With Sound",
                        "Opens Stories with audio unmuted automatically",
                        null, "storiesStartWithSound"),
                createHollowifySwitch(R.drawable.ic_movie, C,
                        "Feed Videos Start With Sound",
                        "Plays home feed videos unmuted automatically",
                        null, "feedVideosStartWithSound"),
                createHollowifySwitch(R.drawable.ic_movie, C,
                        "Reels & Feed Seekbars + 2x Speed",
                        "Unlocks scrubbing seekbars on videos plus 2x long-press speed",
                        null, "hushVideoSeekbarsAndControls"),
                createHollowifySwitch(R.drawable.ic_movie, C,
                        "Background Audio / Video Play",
                        "Keeps Reels and video audio playing when switching apps or locking screen",
                        null, "hushBackgroundPlay"),
                createHollowifySwitch(R.drawable.ic_movie, C,
                        "Picture-in-Picture (PiP) for Reels & Live",
                        "Enters floating 9:16 PiP window when pressing Home on Reels or Live",
                        null, "rexNativePipReelsLive"),
                createHollowifySwitch(R.drawable.ic_eye_off, C,
                        "Hide Already-Seen Reels",
                        "Skips Reels you have already watched when scrolling",
                        null, "hushHideSeenReels"),
                createSwitch(R.drawable.ic_movie, C, getString(R.string.ig_dialog_misc_disable_video_autoplay), "disableVideoAutoPlay")
        ));

        defs.add("STORY ACTIONS & GUARDS");
        defs.add(Arrays.asList(
                createSwitch(R.drawable.ic_at, C, getString(R.string.ig_dialog_misc_view_story_mentions), "enableStoryMentions"),
                createHollowifySwitch(R.drawable.ic_story_ring, C,
                        "Story Tray Long-Press Actions",
                        "Long-press any story ring on home tray to copy username or open profile",
                        null, "enableStoryTrayLongPressActions"),
                createHollowifySwitch(R.drawable.ic_eye, C,
                        "Story Manual Mark Seen Action",
                        "Long-press the Story 3-dot button to manually mark a story seen",
                        null, "enableStoryMarkSeenButton"),
                createHollowifySwitch(R.drawable.ic_story_ring, C,
                        "Story Quick Repost Action",
                        "Adds a quick Repost / Share option when long-pressing the Story 3-dot button",
                        null, "enableStoryRepostButton"),
                createHollowifySwitch(R.drawable.ic_sparkle, C,
                        "Custom Emoji Story Reactions",
                        "Long-press the story reaction bar to react with any custom emoji",
                        null, "sendCustomEmojiReactionsToStory"),
                createHollowifySwitch(R.drawable.ic_shield, C,
                        "Story Poll & Reaction Vote Guard",
                        "Blocks accidental story poll, slider, quiz and quick emoji reactions",
                        null, "rexStoryReactionVoteGuard")
        ));

        defs.add("HISTORY & DETAILS");
        defs.add(Arrays.asList(
                createHollowifySwitchWithConfig(R.drawable.ic_timer, C,
                        "Keep Story Viewers Beyond 24h",
                        "Archives your story viewer lists locally (tap to view saved log)",
                        null, "View Log", "hushKeepStoryViewers",
                        () -> requestInstagramModuleData("story_viewers", "Saved Story Viewers")),
                createHollowifySwitch(R.drawable.ic_timer, C,
                        "Story Exact Timestamp & Info HUD",
                        "Adds Story X-Ray to the Story 3-dot menu showing exact time & media info",
                        null, "rexStoryExactTimestampHud"),
                createHollowifySwitch(R.drawable.ic_timer, C,
                        "Activity History Logger",
                        "Logs viewed stories locally so you can revisit them anytime",
                        null, "enableActivityHistory"),
                createClickableCard(R.drawable.ic_folder, C,
                        "Open Activity History Viewer",
                        "Browse recorded story activity from Instagram",
                        null, "Open", () -> requestInstagramModuleData("activity_history", "Activity History"))
        ));

        showMenu("Stories & Reels", defs);
        currentMenu = "stories_reels";
    }

    // =========================================================
    // INTERACTIVE PICKER & CONFIG DIALOGS FOR HOLLOWIFY & REX
    // =========================================================

    private void pickLikeReactionAnimation() {
        String[] labels = {
                "Default Heart",
                "Ares Like Activation (ARES_LIKE_ACTIVATION)",
                "Laufey Rings (RINGS_LIKE_LAUFEY)",
                "Valentine Confetti (VALENTINE_LIKE)"
        };
        String[] values = {"DEFAULT", "ARES_LIKE_ACTIVATION", "RINGS_LIKE_LAUFEY", "VALENTINE_LIKE"};
        String cur = localCache.getString("likeReactionAnimation", FeatureFlags.likeReactionAnimation);
        int sel = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equalsIgnoreCase(cur)) { sel = i; break; }
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Like Reaction Animation")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    FeatureFlags.likeReactionAnimation = values[which];
                    saveAndBroadcastString("likeReactionAnimation", values[which]);
                    d.dismiss();
                    loadAppearanceMenu();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickStoryRingSizePreset() {
        String[] labels = {"Small (0.82x)", "Default (1.0x)", "Large (1.18x)"};
        String[] values = {"small", "default", "large"};
        String cur = localCache.getString("storyRingSizePreset", FeatureFlags.storyRingSizePreset);
        int sel = 1;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equalsIgnoreCase(cur)) { sel = i; break; }
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Story Ring Size Preset")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    FeatureFlags.storyRingSizePreset = values[which];
                    saveAndBroadcastString("storyRingSizePreset", values[which]);
                    d.dismiss();
                    loadAppearanceMenu();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void editCustomShareDomainDialog() {
        final EditText input = new EditText(requireContext());
        input.setText(localCache.getString("customShareDomain", FeatureFlags.customShareDomain));
        input.setHint("kkinstagram.com or ddinstagram.com");
        int pad = (int) (18 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad, pad, pad);

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Custom Share Link Domain")
                .setMessage("Replaces instagram.com in copied & shared links for rich Discord/Telegram embeds:")
                .setView(input)
                .setPositiveButton("Save", (d, w) -> {
                    String val = input.getText().toString().trim();
                    if (val.isEmpty()) val = "kkinstagram.com";
                    FeatureFlags.customShareDomain = val;
                    saveAndBroadcastString("customShareDomain", val);
                    loadFeedAndAdsMenu();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showNavigationTabsDialog() {
        final String[] tabNames = {"Home Feed", "Search / Explore", "Create (+)", "Reels / Clips", "Direct Inbox", "Profile"};
        final String[] tabKeys = {"home", "search", "create", "reels", "direct", "profile"};
        String current = localCache.getString("navigationVisibleTabs", FeatureFlags.navigationVisibleTabs).toLowerCase(Locale.US);
        final boolean[] checked = new boolean[tabKeys.length];
        for (int i = 0; i < tabKeys.length; i++) {
            checked[i] = current.contains(tabKeys[i]);
        }

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Visible Bottom Navigation Tabs")
                .setMultiChoiceItems(tabNames, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("Save Tabs", (d, w) -> {
                    List<String> chosen = new ArrayList<>();
                    for (int i = 0; i < tabKeys.length; i++) {
                        if (checked[i]) chosen.add(tabKeys[i]);
                    }
                    if (chosen.isEmpty()) chosen.add("home");
                    String joined = String.join(",", chosen);
                    FeatureFlags.navigationVisibleTabs = joined;
                    saveAndBroadcastString("navigationVisibleTabs", joined);
                    Toast.makeText(requireContext(), "Visible tabs saved: " + joined, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void editCustomDateFormatDialog() {
        final EditText input = new EditText(requireContext());
        input.setText(localCache.getString("customDateFormat", FeatureFlags.customDateFormat));
        input.setHint("dd/MM/yyyy HH:mm");
        int pad = (int) (18 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad, pad, pad);

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Custom Date Format (SimpleDateFormat)")
                .setView(input)
                .setPositiveButton("Save", (d, w) -> {
                    String val = input.getText().toString().trim();
                    if (val.isEmpty()) val = "dd/MM/yyyy HH:mm";
                    FeatureFlags.customDateFormat = val;
                    saveAndBroadcastString("customDateFormat", val);
                    loadAppearanceMenu();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void editHiddenUiElementsDialog() {
        final EditText input = new EditText(requireContext());
        input.setText(localCache.getString("hiddenUiElementIds", FeatureFlags.hiddenUiElementIds));
        input.setHint("Comma-separated view IDs (e.g. tab_bar_shadow,clips_tab)");
        int pad = (int) (18 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad, pad, pad);

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Hidden UI Element IDs")
                .setMessage("Enter comma-separated Instagram view resource entry names to hide:")
                .setView(input)
                .setPositiveButton("Save", (d, w) -> {
                    String val = input.getText().toString().trim();
                    FeatureFlags.hiddenUiElementIds = val;
                    saveAndBroadcastString("hiddenUiElementIds", val);
                    Toast.makeText(requireContext(), "Hidden UI IDs updated", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickRexAutoUnsendDelay() {
        String[] labels = {"5 seconds", "15 seconds", "30 seconds", "60 seconds (1m)", "300 seconds (5m)"};
        int[] values = {5, 15, 30, 60, 300};
        int cur = localCache.getInt("rexAutoUnsendAfterSeenSec", FeatureFlags.rexAutoUnsendAfterSeenSec);
        int sel = 2;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == cur) { sel = i; break; }
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Auto-Unsend After Seen Delay")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    FeatureFlags.rexAutoUnsendAfterSeenSec = values[which];
                    saveAndBroadcastInt("rexAutoUnsendAfterSeenSec", values[which]);
                    d.dismiss();
                    loadMessagingMenu();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickConfirmRefreshScope() {
        String[] labels = {"Feed & Reels (Both)", "Home Feed Only", "Reels Only"};
        String[] values = {"both", "feed", "reels"};
        String cur = localCache.getString("confirmRefreshScope", FeatureFlags.confirmRefreshScope);
        int sel = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equalsIgnoreCase(cur)) { sel = i; break; }
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Confirm Pull-to-Refresh Scope")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    FeatureFlags.confirmRefreshScope = values[which];
                    saveAndBroadcastString("confirmRefreshScope", values[which]);
                    d.dismiss();
                    loadMiscMenu();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickDmMarkSeenControlMode() {
        String[] labels = {"Header Eye Button (Default)", "Hold Gallery Button"};
        String[] values = {"eye", "hold_gallery"};
        String cur = localCache.getString("dmMarkSeenControlMode", FeatureFlags.dmMarkSeenControlMode);
        int sel = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equalsIgnoreCase(cur)) { sel = i; break; }
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("DM Mark Seen Trigger Mode")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    FeatureFlags.dmMarkSeenControlMode = values[which];
                    saveAndBroadcastString("dmMarkSeenControlMode", values[which]);
                    d.dismiss();
                    loadGhostMenu();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickReelDownloadControlMode() {
        String[] labels = {"3-Dot Menu Only", "Long-Press Like Button", "Both (Menu + Like Long-Press)"};
        String[] values = {"menu", "like_long_press", "both"};
        String cur = localCache.getString("reelDownloadControlMode", FeatureFlags.reelDownloadControlMode);
        int sel = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equalsIgnoreCase(cur)) { sel = i; break; }
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Reel Download Trigger Mode")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    FeatureFlags.reelDownloadControlMode = values[which];
                    saveAndBroadcastString("reelDownloadControlMode", values[which]);
                    d.dismiss();
                    loadDownloaderMenu();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickNavigationDefaultTab() {
        String[] labels = {"Home Feed", "Search / Explore", "Reels / Clips", "Create (+)", "Direct Inbox", "Profile"};
        String[] values = {"home", "search", "reels", "create", "direct", "profile"};
        String cur = localCache.getString("navigationDefaultTab", FeatureFlags.navigationDefaultTab);
        int sel = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equalsIgnoreCase(cur)) { sel = i; break; }
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Default Startup Tab")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    FeatureFlags.navigationDefaultTab = values[which];
                    saveAndBroadcastString("navigationDefaultTab", values[which]);
                    d.dismiss();
                    loadAppearanceMenu();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void editNavigationTabOrderDialog() {
        final EditText input = new EditText(requireContext());
        input.setText(localCache.getString("navigationTabOrder", FeatureFlags.navigationTabOrder));
        input.setHint("home,search,reels,create,direct,profile");
        int pad = (int) (18 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad, pad, pad);

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Bottom Navigation Tab Order")
                .setMessage("Enter comma-separated tab keys in desired left-to-right order (home, search, reels, create, direct, profile):")
                .setView(input)
                .setPositiveButton("Save Order", (d, w) -> {
                    String val = input.getText().toString().trim().toLowerCase(Locale.US);
                    if (val.isEmpty()) val = "home,search,reels,create,direct,profile";
                    FeatureFlags.navigationTabOrder = val;
                    saveAndBroadcastString("navigationTabOrder", val);
                    Toast.makeText(requireContext(), "Tab order saved (restart Instagram to apply)", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * Fetches live data (Story Viewers, Activity History, DM Edit History, Live Traffic)
     * directly from the running Instagram process via IPC broadcast, with graceful timeout notice.
     */
    private void requestInstagramModuleData(final String dataType, final String fallbackTitle) {
        if (!isAdded() || getContext() == null) return;
        final Context appCtx = requireContext().getApplicationContext();
        final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
        final boolean[] responded = {false};

        final android.content.BroadcastReceiver[] holder = new android.content.BroadcastReceiver[1];
        holder[0] = new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                if (responded[0]) return;
                String rt = intent.getStringExtra("data_type");
                if (!dataType.equals(rt)) return;
                responded[0] = true;
                try { appCtx.unregisterReceiver(this); } catch (Throwable ignored) {}
                String title = intent.getStringExtra("title");
                String body = intent.getStringExtra("body");
                handler.post(() -> showFetchedDataDialog(
                        title != null ? title : fallbackTitle,
                        body != null ? body : "No data captured yet."));
            }
        };

        IntentFilter filter = new IntentFilter("me.arshman.igenhancer.ACTION_MODULE_DATA_REPLY");
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            appCtx.registerReceiver(holder[0], filter, Context.RECEIVER_EXPORTED);
        } else {
            androidx.core.content.ContextCompat.registerReceiver(appCtx, holder[0], filter, androidx.core.content.ContextCompat.RECEIVER_EXPORTED);
        }

        for (String pkg : me.arshman.igenhancer.utils.core.CommonUtils.SUPPORTED_PACKAGES) {
            Intent req = new Intent("me.arshman.igenhancer.ACTION_REQUEST_MODULE_DATA");
            req.setPackage(pkg);
            req.putExtra("data_type", dataType);
            appCtx.sendBroadcast(req);
        }

        handler.postDelayed(() -> {
            if (responded[0]) return;
            responded[0] = true;
            try { appCtx.unregisterReceiver(holder[0]); } catch (Throwable ignored) {}
            showFetchedDataDialog(fallbackTitle,
                    "Instagram is not currently running in the background or LSPosed hook is not active.\n\nOpen Instagram first, use the feature, then return here to inspect live data.");
        }, 1200L);
    }

    private void showFetchedDataDialog(String title, String body) {
        if (!isAdded() || getContext() == null) return;
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(title)
                .setMessage(body)
                .setPositiveButton("Close", null)
                .setNeutralButton("Copy", (d, w) -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager)
                            requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText(title, body));
                        Toast.makeText(requireContext(), "Copied to clipboard", Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    // =========================================================
    // EXISTING SUB-MENUS (DEV, GHOST, ADS, CLEAN FEED, ETC.)
    // =========================================================

    // ── 11. Developer ────────────────────────────────────────────────────────

    private void loadDevMenu() {
        List<Object> defs = new ArrayList<>();
        final String C = "#E1306C";

        defs.add(getString(R.string.feat_features));
        defs.add(Arrays.asList(
                createSwitch(R.drawable.ic_tune, C, getString(R.string.ig_dialog_dev_enable), "isDevEnabled"),
                createSwitch(R.drawable.ic_block, C, getString(R.string.ig_dialog_dev_remove_build_expired), "removeBuildExpiredPopup"),
                createHollowifySwitch(R.drawable.ic_sparkle, C,
                        "Local Instagram+ Unlock",
                        "Unlocks client-side Instagram Plus benefits, custom app icon & feature flags locally",
                        null, "localInstagramPlus")
        ));

        defs.add(getString(R.string.feat_config));
        defs.add(Arrays.asList(
                createClickable(R.drawable.ic_download, C, getString(R.string.ig_dialog_dev_import), this::importDevConfig),
                createClickable(R.drawable.ic_upload, C, getString(R.string.ig_dialog_dev_export), this::exportDevConfig),
                createClickable(R.drawable.ic_restart, C, getString(R.string.ig_dialog_dev_restore_default_config), this::restoreDefaultConfig)
        ));

        defs.add("DIAGNOSTICS & STABILITY");
        defs.add(Arrays.asList(
                createHollowifySwitchWithConfig(R.drawable.ic_search, C,
                        "Live API & GraphQL Traffic Inspector",
                        "Captures live REST & GraphQL requests in a ring buffer (tap to inspect)",
                        null, "Inspect", "rexLiveTrafficInspector",
                        () -> requestInstagramModuleData("live_traffic", "Live API & GraphQL Traffic")),
                createHollowifySwitch(R.drawable.ic_check_circle, C,
                        "Anti-Ban Rate-Limit Circuit Breaker",
                        "Detects rate-limit responses and pauses automated unsend queues safely",
                        null, "rexSmartAntiBanCircuitBreaker"),
                createHollowifySwitch(R.drawable.ic_block, C,
                        "Disable Rage-Shake Bug Popup",
                        "Disables the shake-to-report bug popup inside Instagram",
                        null, "rexDisableRageShakeBugPopup"),
                createSwitch(R.drawable.ic_notification, C, getString(R.string.ig_dialog_misc_show_feature_toasts), "showFeatureToasts")
        ));

        showMenu("Developer", defs);
        currentMenu = "dev";
    }

    // ── 1. Ghost Mode ────────────────────────────────────────────────────────

    private void loadGhostMenu() {
        List<Object> defs = new ArrayList<>();
        final String C = "#E1306C";
        String seenTrigger = localCache.getString("dmMarkSeenControlMode", FeatureFlags.dmMarkSeenControlMode);

        defs.add(getString(R.string.feat_quick_toggle));
        defs.add(Arrays.asList(
                createNav(R.drawable.ic_tune, C, getString(R.string.ig_dialog_customize_quick_toggle), this::loadQuickTogglesMenu),
                createClickableCard(R.drawable.ic_eye, C,
                        "DM Mark Seen Trigger",
                        "Choose how to manually mark a Direct thread seen while Ghost Seen is active",
                        null, seenTrigger, this::pickDmMarkSeenControlMode)
        ));

        defs.add("STEALTH & RECEIPTS");
        defs.add(Arrays.asList(
                createMasterSwitch(getString(R.string.ig_dialog_enable_disable_all), Arrays.asList(
                        "isGhostSeen", "isGhostTyping", "isGhostStory", "isGhostLive",
                        "allowScreenshots", "isGhostScreenshot", "isGhostViewOnce",
                        "permanentViewMode", "enableUnlimitedReplays", "keepEphemeralMessages", "keepUnsentMessages"
                )),
                createSwitch(R.drawable.ic_eye_off, C, getString(R.string.ig_dialog_ghost_hide_dm_seen), "isGhostSeen"),
                createSwitch(R.drawable.ic_chat, C, getString(R.string.ig_dialog_ghost_hide_typing), "isGhostTyping"),
                createSwitch(R.drawable.ic_story_ring, C, getString(R.string.ig_dialog_ghost_hide_story_views), "isGhostStory"),
                createSwitch(R.drawable.ic_live, C, getString(R.string.ig_dialog_ghost_hide_live_presence), "isGhostLive"),
                createSwitch(R.drawable.ic_camera, C, getString(R.string.ig_dialog_ghost_allow_screenshots_dms), "allowScreenshots"),
                createSwitch(R.drawable.ic_camera, C, getString(R.string.ig_dialog_ghost_bypass_screenshot), "isGhostScreenshot"),
                createSwitch(R.drawable.ic_eye_off, C, getString(R.string.ig_dialog_ghost_hide_view_once), "isGhostViewOnce"),
                createSwitch(R.drawable.ic_eye, C, getString(R.string.ig_dialog_ghost_permanent_view_once), "permanentViewMode"),
                createHollowifySwitch(R.drawable.ic_restart, C,
                        "Unlimited View-Once & Replay Media",
                        "Resets replay counters so disappearing photos and videos can be replayed endlessly",
                        null, "enableUnlimitedReplays"),
                createSwitch(R.drawable.ic_timer, C, getString(R.string.ig_dialog_ghost_keep_disappearing), "keepEphemeralMessages"),
                createSwitch(R.drawable.ic_chat, C, getString(R.string.ig_dialog_ghost_keep_unsent), "keepUnsentMessages")
        ));

        defs.add("SMART RECEIPTS, PRESENCE & PRIVACY");
        defs.add(Arrays.asList(
                createHollowifySwitch(R.drawable.ic_check_circle, C,
                        "Mark Texts Seen After Reply",
                        "Sends a seen receipt automatically when you reply while Ghost Seen is active",
                        null, "markTextsSeenAfterReply"),
                createHollowifySwitch(R.drawable.ic_story_ring, C,
                        "Story Interaction Sends Seen",
                        "Sends story seen receipt when you like, vote, or reply to a story",
                        null, "storyInteractionSendsSeen"),
                createHollowifySwitch(R.drawable.ic_eye_off, C,
                        "Hide Voice Message Seen",
                        "Listen to Direct voice notes without sending played/seen receipts",
                        null, "hideVoiceMessageSeen"),
                createHollowifySwitch(R.drawable.ic_eye, C,
                        "True Invisible Presence",
                        "Hides your online status while still letting you see friends' green dots",
                        null, "rexTrueInvisiblePresence"),
                createHollowifySwitch(R.drawable.ic_tune, C,
                        "Per-Chat Ghost Rules",
                        "Set custom Seen, View-Once and Screenshot rules per individual DM thread",
                        null, "rexPerChatGhostRules"),
                createHollowifySwitch(R.drawable.ic_eye_off, C,
                        "Ghost Mode on Friend Map",
                        "Blocks your location updates on Friend Map while viewing friends' pins",
                        null, "rexGhostFriendMap"),
                createSwitch(R.drawable.ic_timer, C, getString(R.string.ig_dialog_misc_spoof_last_seen), "spoofLastSeen"),
                createHollowifySwitch(R.drawable.ic_block, C,
                        "Audio & Video Call Blocker",
                        "Blocks accidental outgoing and incoming Instagram voice/video calls",
                        null, "hushCallBlocker"),
                createHollowifySwitch(R.drawable.ic_camera, C,
                        "Strip Photo EXIF & GPS Location",
                        "Removes GPS coordinates and camera metadata from photos before uploading",
                        null, "hushStripPhotoExifLocation")
        ));

        showMenu("Ghost Mode", defs);
        currentMenu = "ghost";
    }

    private void loadQuickTogglesMenu() {
        List<Object> defs = new ArrayList<>();
        final String C = "#E1306C";

        defs.add(getString(R.string.feat_features));
        defs.add(Arrays.asList(
                createMasterSwitch(getString(R.string.ig_dialog_enable_disable_all), Arrays.asList(
                        "quickToggleSeen", "quickToggleTyping", "quickToggleScreenshot",
                        "quickToggleViewOnce", "quickToggleStory", "quickToggleLive",
                        "quickToggleEphemeral", "quickTogglePermanentView",
                        "quickToggleAllowScreenshots"
                )),
                createSwitch(R.drawable.ic_eye_off, C, getString(R.string.ig_dialog_quick_hide_seen), "quickToggleSeen"),
                createSwitch(R.drawable.ic_chat, C, getString(R.string.ig_dialog_quick_hide_typing), "quickToggleTyping"),
                createSwitch(R.drawable.ic_camera, C, getString(R.string.ig_dialog_quick_disable_screenshot), "quickToggleScreenshot"),
                createSwitch(R.drawable.ic_eye_off, C, getString(R.string.ig_dialog_quick_hide_view_once), "quickToggleViewOnce"),
                createSwitch(R.drawable.ic_story_ring, C, getString(R.string.ig_dialog_quick_hide_story_seen), "quickToggleStory"),
                createSwitch(R.drawable.ic_live, C, getString(R.string.ig_dialog_quick_hide_live_seen), "quickToggleLive"),
                createSwitch(R.drawable.ic_timer, C, getString(R.string.ig_dialog_quick_keep_ephemeral), "quickToggleEphemeral"),
                createSwitch(R.drawable.ic_eye, C, getString(R.string.ig_dialog_quick_permanent_view), "quickTogglePermanentView"),
                createSwitch(R.drawable.ic_camera, C, getString(R.string.ig_dialog_quick_allow_screenshots), "quickToggleAllowScreenshots")
        ));

        showMenu(getString(R.string.ig_dialog_section_quick_toggle), defs);
        currentMenu = "qt";
    }

    // ── 4. Distraction Free ──────────────────────────────────────────────────

    private void loadDistractionMenu() {
        List<Object> defs = new ArrayList<>();
        final String C = "#E1306C";

        List<String> distractionKeys = Arrays.asList(
                "disableStories", "disableFeed", "disableReels",
                "disableReelsExceptDM", "disableExplore", "disableComments"
        );

        FeatureItem extreme = createSwitch(R.drawable.ic_block, "#FF5A6E", getString(R.string.ig_dialog_distraction_extreme_mode), "isExtremeMode");
        extreme.textColor = 0xFFFF5A6E;
        extreme.isExtreme = true;
        extreme.requiresAnyOf = distractionKeys;

        defs.add(getString(R.string.feat_danger_zone));
        defs.add(Arrays.asList(extreme));

        FeatureItem masterSwitch = createMasterSwitch(getString(R.string.ig_dialog_enable_disable_all), distractionKeys);
        masterSwitch.disabledWhenTrue = "isExtremeMode";

        FeatureItem disableReels = createSwitchWithCascadeOff(R.drawable.ic_movie, C, getString(R.string.ig_dialog_distraction_disable_reels), "disableReels", "disableReelsExceptDM");
        disableReels.disabledWhenTrue = "isExtremeMode";

        FeatureItem disableReelsExceptDM = createSwitchWithDependency(R.drawable.ic_movie, C, getString(R.string.ig_dialog_distraction_disable_reels_except_dm), "disableReelsExceptDM", "disableReels");
        disableReelsExceptDM.disabledWhenTrue = "isExtremeMode";

        defs.add(getString(R.string.feat_features));
        defs.add(Arrays.asList(
                masterSwitch,
                createSwitchLockedByExtreme(R.drawable.ic_story_ring, C, getString(R.string.ig_dialog_distraction_disable_stories), "disableStories"),
                createSwitchLockedByExtreme(R.drawable.ic_block, C, getString(R.string.ig_dialog_distraction_disable_feed), "disableFeed"),
                disableReels,
                disableReelsExceptDM,
                createSwitchLockedByExtreme(R.drawable.ic_search, C, getString(R.string.ig_dialog_distraction_disable_explore), "disableExplore"),
                createSwitchLockedByExtreme(R.drawable.ic_chat, C, getString(R.string.ig_dialog_distraction_disable_comments), "disableComments"),
                createSwitch(R.drawable.ic_block, C, getString(R.string.ig_dialog_misc_disable_discover_people), "disableDiscoverPeople")
        ));

        showMenu("Distraction Free", defs);
        currentMenu = "distract";
    }

    private FeatureItem createSwitchLockedByExtreme(int iconRes, String accentHex, String title, String prefKey) {
        FeatureItem item = createSwitch(iconRes, accentHex, title, prefKey);
        item.disabledWhenTrue = "isExtremeMode";
        return item;
    }

    // ── 9. Miscellaneous ─────────────────────────────────────────────────────

    private void loadMiscMenu() {
        List<Object> defs = new ArrayList<>();
        final String C = "#E1306C";
        String refreshScope = localCache.getString("confirmRefreshScope", FeatureFlags.confirmRefreshScope);

        defs.add("PROFILE & TEXT TOOLS");
        defs.add(Arrays.asList(
                createHollowifySwitch(R.drawable.ic_content_copy, C,
                        "Copy Profile Bio on Long-Press",
                        "Copies full profile bio text when long-pressing on a profile",
                        null, "enableCopyBio"),
                createHollowifySwitch(R.drawable.ic_info, C,
                        "Profile X-Ray Card (Long-Press Username)",
                        "Long-press a profile username to inspect bio & profile details",
                        null, "rexOneTapProfileXrayCard"),
                createSwitch(R.drawable.ic_content_copy, C, getString(R.string.ig_dialog_misc_copy_caption), "enableCaptionCopy"),
                createSwitch(R.drawable.ic_content_copy, C, getString(R.string.ig_dialog_misc_copy_comment), "enableCopyComment"),
                createSwitch(R.drawable.ic_search, C, getString(R.string.ig_dialog_misc_photo_zoom), "enablePhotoZoom"),
                createHollowifySwitch(R.drawable.ic_info, C,
                        "Profile \"Follows You\" Badge",
                        "Shows whether a user follows you back on their profile header",
                        null, "hushShowFollowsYou"),
                createSwitch(R.drawable.ic_notification, C, getString(R.string.ig_dialog_misc_show_follower_toast), "showFollowerToast")
        ));

        defs.add("INTERACTION GUARDS");
        defs.add(Arrays.asList(
                createSwitch(R.drawable.ic_heart, C, getString(R.string.ig_dialog_misc_disable_double_tap_like), "disableDoubleTapLike"),
                createSwitch(R.drawable.ic_block, C, getString(R.string.ig_dialog_misc_disable_repost), "disableRepost"),
                createHollowifySwitch(R.drawable.ic_shield, C,
                        "Confirm Like / Follow / Call Actions",
                        "Asks for confirmation before liking, following, or starting a call",
                        null, "hushConfirmActions"),
                createHollowifySwitchWithConfig(R.drawable.ic_restart, C,
                        "Confirm Before Pull-to-Refresh",
                        "Asks before refreshing so you don't lose your scroll position (tap for scope)",
                        null, refreshScope, "enableConfirmRefresh", this::pickConfirmRefreshScope)
        ));

        showMenu("Miscellaneous", defs);
        currentMenu = "misc";
    }

    // ── 10. Lock & Privacy ───────────────────────────────────────────────────

    private void loadLockAndPrivacyMenu() {
        List<Object> defs = new ArrayList<>();
        final String C = "#E1306C";

        defs.add("APP & DIRECT LOCK");
        defs.add(Arrays.asList(
                createSwitch(R.drawable.ic_shield, C, getString(R.string.ig_dialog_misc_lock_dms), "lockDirectMessages"),
                createSwitch(R.drawable.ic_shield, C, getString(R.string.ig_dialog_misc_lock_whole_app), "lockWholeApp"),
                createSwitch(R.drawable.ic_shield, C, getString(R.string.ig_dialog_misc_lock_fingerprint), "lockUseFingerprint"),
                createHollowifySwitch(R.drawable.ic_shield, C,
                        "Biometric Deep-Link Guard",
                        "Requires biometric authentication before opening Direct notification deep-links",
                        null, "rexHardwareBiometricDeepLinkGuard")
        ));

        defs.add("HIDDEN CHATS & STEALTH");
        defs.add(Arrays.asList(
                createSwitch(R.drawable.ic_eye_off, C, getString(R.string.ig_dialog_misc_hide_chats), "hideSpecificChats"),
                createHollowifySwitch(R.drawable.ic_eye_off, C,
                        "Stealth Panic Decoy Mode",
                        "Long-press the Instagram home logo to instantly hide all module icons & menus",
                        null, "rexStealthPanicDecoyMode")
        ));

        double lat = 0.0, lng = 0.0;
        try { lat = Double.parseDouble(localCache.getString("spoofLat", "0")); } catch (Throwable ignored) {}
        try { lng = Double.parseDouble(localCache.getString("spoofLng", "0")); } catch (Throwable ignored) {}
        String coordLabel = (lat == 0.0 && lng == 0.0)
                ? getString(R.string.ig_dialog_location_unset)
                : getString(R.string.ig_dialog_location_current, lat, lng);

        defs.add("LOCATION SPOOFER");
        defs.add(Arrays.asList(
                createSwitch(R.drawable.ic_pin, C, getString(R.string.ig_dialog_location_spoof_enable), "spoofLocation"),
                createClickable(R.drawable.ic_pin, C,
                        getString(R.string.ig_dialog_location_pick) + " — " + coordLabel, () -> {
                            double curLat = 0.0, curLng = 0.0;
                            try { curLat = Double.parseDouble(localCache.getString("spoofLat", "0")); } catch (Throwable ignored) {}
                            try { curLng = Double.parseDouble(localCache.getString("spoofLng", "0")); } catch (Throwable ignored) {}
                            Intent i = new Intent(requireContext(), LocationPickerActivity.class);
                            i.putExtra(LocationPickerActivity.EXTRA_LAT, curLat);
                            i.putExtra(LocationPickerActivity.EXTRA_LNG, curLng);
                            locationPickerLauncher.launch(i);
                        })
        ));

        showMenu("Lock & Privacy", defs);
        currentMenu = "lock_privacy";
    }

    // ── 8. Appearance ────────────────────────────────────────────────────────

    private void loadAppearanceMenu() {
        List<Object> defs = new ArrayList<>();
        final String C = "#E1306C";
        String likeAnim = localCache.getString("likeReactionAnimation", FeatureFlags.likeReactionAnimation);
        String ringSize = localCache.getString("storyRingSizePreset", FeatureFlags.storyRingSizePreset);
        String dateFmt = localCache.getString("customDateFormat", FeatureFlags.customDateFormat);
        String defaultTab = localCache.getString("navigationDefaultTab", FeatureFlags.navigationDefaultTab);

        defs.add(getString(R.string.theme_section_colors));
        defs.add(Arrays.asList(
                createSwitch(R.drawable.ic_palette, C, getString(R.string.theme_enable), "customThemeEnabled"),
                createClickable(R.drawable.ic_palette, C, getString(R.string.theme_customize), () ->
                        themeCustomizerLauncher.launch(new Intent(requireContext(), ThemeCustomizerActivity.class))),
                createHollowifySwitch(R.drawable.ic_palette, C,
                        "Pure Black AMOLED Theme",
                        "Overrides Instagram dark surfaces to true #000000 pitch black",
                        null, "hushPureBlackAmoled")
        ));

        File fontFile = new File(requireContext().getFilesDir(), PrefsSyncProvider.FILE_CUSTOM_FONT);
        File emojiFile = new File(requireContext().getFilesDir(), PrefsSyncProvider.FILE_CUSTOM_EMOJI);
        boolean hasFont = fontFile.isFile() && fontFile.length() > 0L;
        boolean hasEmoji = emojiFile.isFile() && emojiFile.length() > 0L;

        List<FeatureItem> fontItems = new ArrayList<>();
        fontItems.add(createSwitch(R.drawable.ic_palette, C, getString(R.string.ig_dialog_misc_custom_font), "customFontEnabled"));
        fontItems.add(createClickable(R.drawable.ic_palette, C,
                getString(R.string.ig_custom_font_pick) + (hasFont ? " (Loaded)" : ""),
                () -> fontPickerLauncher.launch(new String[]{"font/*", "application/x-font-ttf", "application/x-font-otf", "application/octet-stream", "*/*"})));
        if (hasFont) {
            fontItems.add(createClickable(R.drawable.ic_delete, "#FF5A6E",
                    "Clear Custom Font", () -> clearCustomFontOrEmoji(false)));
        }
        fontItems.add(createSwitch(R.drawable.ic_palette, C, getString(R.string.ig_dialog_misc_custom_emoji), "customEmojiEnabled"));
        fontItems.add(createClickable(R.drawable.ic_palette, C,
                getString(R.string.ig_custom_emoji_pick) + (hasEmoji ? " (Loaded)" : ""),
                () -> emojiPickerLauncher.launch(new String[]{"font/*", "application/x-font-ttf", "application/x-font-otf", "application/octet-stream", "*/*"})));
        if (hasEmoji) {
            fontItems.add(createClickable(R.drawable.ic_delete, "#FF5A6E",
                    "Clear Custom Emoji", () -> clearCustomFontOrEmoji(true)));
        }

        defs.add(getString(R.string.theme_section_fonts));
        defs.add(fontItems);

        defs.add("NAVIGATION & MENUS");
        defs.add(Arrays.asList(
                createHollowifySwitchWithConfig(R.drawable.ic_tune, C,
                        "Navigation Bar Tab Customizer",
                        "Choose which bottom navigation tabs are visible (tap to customize)",
                        null, "Customize", "enableNavigationTabCustomization", this::showNavigationTabsDialog),
                createClickableCard(R.drawable.ic_tune, C,
                        "Reorder Bottom Navigation Tabs",
                        "Arrange the left-to-right order of bottom navigation tabs",
                        null, "Reorder", this::editNavigationTabOrderDialog),
                createClickableCard(R.drawable.ic_tune, C,
                        "Default Startup Tab",
                        "Choose which tab opens when Instagram launches",
                        null, defaultTab, this::pickNavigationDefaultTab),
                createHollowifySwitch(R.drawable.ic_palette, C,
                        "Remove Empty Bottom Space",
                        "Collapses extra bottom inset spacer below the navigation bar",
                        null, "removeEmptyBottomSpace"),
                createHollowifySwitch(R.drawable.ic_tune, C,
                        "Restore Classic Post & Reel Menu",
                        "Reverts the simplified post/reel 3-dot sheet back to the full vertical menu",
                        null, "restoreOldPostReelContextMenu"),
                createHollowifySwitch(R.drawable.ic_tune, C,
                        "More Options on Post Menu",
                        "Shows full expanded actions & quick tools inside feed post menus",
                        null, "moreOptionsOnPost")
        ));

        defs.add("ANIMATIONS, SHARE SHEET & UI HIDER");
        defs.add(Arrays.asList(
                createHollowifySwitchWithConfig(R.drawable.ic_heart, C,
                        "Custom Like Reaction Animation",
                        "Tap to pick special like burst animations (Ares, Laufey Rings, Valentine)",
                        null, likeAnim, "changeLikeReactions", this::pickLikeReactionAnimation),
                createHollowifySwitchWithConfig(R.drawable.ic_story_ring, C,
                        "Customize Story Ring Size",
                        "Tap to scale home story tray rings (Small, Default, Large)",
                        null, ringSize, "customizeStoryRingSize", this::pickStoryRingSizePreset),
                createHollowifySwitch(R.drawable.ic_sparkle, C,
                        "Share Sheet Emoji Shortcut Bar",
                        "Adds 1-tap reaction emoji chips at the top of the share bottom sheet",
                        null, "enableShareSheetEmojiShortcuts"),
                createHollowifySwitch(R.drawable.ic_block, C,
                        "Disable Group Creation From Share Sheet",
                        "Prevents creating a group chat when sharing to multiple recipients",
                        null, "disableGroupCreationFromShareSheet"),
                createHollowifySwitchWithConfig(R.drawable.ic_eye_off, C,
                        "Tap-to-Capture & Hide UI Element IDs",
                        "Long-press views to capture IDs or tap here to manage hidden IDs",
                        null, "Manage IDs", "captureUiElementIdsEnabled", this::editHiddenUiElementsDialog)
        ));

        defs.add("CUSTOM DATE FORMAT");
        defs.add(Arrays.asList(
                createHollowifySwitchWithConfig(R.drawable.ic_timer, C,
                        "Custom Post Timestamp Format",
                        "Appends exact date/time to relative timestamps (tap to edit format)",
                        null, dateFmt, "enableCustomDateFormat", this::editCustomDateFormatDialog),
                createSwitch(R.drawable.ic_timer, C, "Format Feed Timestamps", "customDateFormatFeed"),
                createSwitch(R.drawable.ic_timer, C, "Format Comment Timestamps", "customDateFormatComments"),
                createSwitch(R.drawable.ic_timer, C, "Format Reels Timestamps", "customDateFormatReels"),
                createSwitch(R.drawable.ic_timer, C, "Format Stories Timestamps", "customDateFormatStories"),
                createSwitch(R.drawable.ic_timer, C, "Format Direct Message Timestamps", "customDateFormatDirect")
        ));

        showMenu("Appearance", defs);
        currentMenu = "appearance";
    }

    private void handlePickedFontOrEmoji(Uri uri, boolean isEmoji) {
        String targetName = isEmoji ? PrefsSyncProvider.FILE_CUSTOM_EMOJI : PrefsSyncProvider.FILE_CUSTOM_FONT;
        File outFile = new File(requireContext().getFilesDir(), targetName);
        File tmpFile = new File(requireContext().getCacheDir(), targetName + ".tmp");
        try (InputStream in = requireContext().getContentResolver().openInputStream(uri);
             FileOutputStream fos = new FileOutputStream(tmpFile, false)) {
            if (in == null) {
                Toast.makeText(requireContext(), "Unable to open selected file", Toast.LENGTH_SHORT).show();
                return;
            }
            byte[] buf = new byte[16384];
            int read;
            while ((read = in.read(buf)) > 0) {
                fos.write(buf, 0, read);
            }
            fos.flush();

            Typeface test = Typeface.createFromFile(tmpFile);
            if (test == null) {
                tmpFile.delete();
                Toast.makeText(requireContext(), "Invalid .ttf / .otf font file", Toast.LENGTH_SHORT).show();
                return;
            }
            if (outFile.exists()) outFile.delete();
            if (!tmpFile.renameTo(outFile)) {
                try (InputStream in2 = new java.io.FileInputStream(tmpFile);
                     FileOutputStream fos2 = new FileOutputStream(outFile, false)) {
                    while ((read = in2.read(buf)) > 0) fos2.write(buf, 0, read);
                    fos2.flush();
                }
                tmpFile.delete();
            }

            long syncTs = System.currentTimeMillis();
            String enabledKey = isEmoji ? "customEmojiEnabled" : "customFontEnabled";
            String pathKey = isEmoji ? "customEmojiPath" : "customFontPath";
            String pathVal = outFile.getAbsolutePath();

            localCache.edit()
                    .putBoolean(enabledKey, true)
                    .putString(pathKey, pathVal)
                    .putLong(CommonUtils.EXTRA_SYNC_TS, syncTs)
                    .commit();
            makeLocalCacheWorldReadable();

            if (isEmoji) {
                FeatureFlags.customEmojiEnabled = true;
                FeatureFlags.customEmojiPath = pathVal;
            } else {
                FeatureFlags.customFontEnabled = true;
                FeatureFlags.customFontPath = pathVal;
            }
            SettingsManager.saveAllFlags();

            Intent bToggle = new Intent(CommonUtils.ACTION_UPDATE_PREF);
            bToggle.putExtra("key", enabledKey);
            bToggle.putExtra("value", true);
            bToggle.putExtra(CommonUtils.EXTRA_SYNC_TS, syncTs);
            CommonUtils.broadcastToInstagram(requireContext(), bToggle);

            sendStringBroadcast(pathKey, pathVal);

            Toast.makeText(requireContext(),
                    (isEmoji ? "Emoji font" : "Custom font") + " saved — restart Instagram to apply",
                    Toast.LENGTH_LONG).show();
            if ("appearance".equals(currentMenu)) loadAppearanceMenu();
        } catch (Throwable t) {
            tmpFile.delete();
            Toast.makeText(requireContext(), "Font load failed: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void clearCustomFontOrEmoji(boolean isEmoji) {
        String targetName = isEmoji ? PrefsSyncProvider.FILE_CUSTOM_EMOJI : PrefsSyncProvider.FILE_CUSTOM_FONT;
        try {
            new File(requireContext().getFilesDir(), targetName).delete();
        } catch (Throwable ignored) {}
        String enabledKey = isEmoji ? "customEmojiEnabled" : "customFontEnabled";
        String pathKey = isEmoji ? "customEmojiPath" : "customFontPath";
        long syncTs = System.currentTimeMillis();

        localCache.edit()
                .putBoolean(enabledKey, false)
                .putString(pathKey, "")
                .putLong(CommonUtils.EXTRA_SYNC_TS, syncTs)
                .commit();
        makeLocalCacheWorldReadable();

        if (isEmoji) {
            FeatureFlags.customEmojiEnabled = false;
            FeatureFlags.customEmojiPath = "";
        } else {
            FeatureFlags.customFontEnabled = false;
            FeatureFlags.customFontPath = "";
        }
        SettingsManager.saveAllFlags();

        Intent bToggle = new Intent(CommonUtils.ACTION_UPDATE_PREF);
        bToggle.putExtra("key", enabledKey);
        bToggle.putExtra("value", false);
        bToggle.putExtra(CommonUtils.EXTRA_SYNC_TS, syncTs);
        CommonUtils.broadcastToInstagram(requireContext(), bToggle);
        sendStringBroadcast(pathKey, "");

        Toast.makeText(requireContext(),
                (isEmoji ? "Custom emoji" : "Custom font") + " cleared",
                Toast.LENGTH_SHORT).show();
        if ("appearance".equals(currentMenu)) loadAppearanceMenu();
    }

    private String qualityLabel(int h) {
        if (h == 360) return getString(R.string.ig_dialog_quality_360);
        if (h == 480) return getString(R.string.ig_dialog_quality_480);
        if (h == 720) return getString(R.string.ig_dialog_quality_720);
        if (h == 1080) return getString(R.string.ig_dialog_quality_1080);
        if (h == Integer.MAX_VALUE) return getString(R.string.ig_dialog_quality_max);
        return getString(R.string.ig_dialog_quality_auto);
    }

    // ── 7. Media Quality ─────────────────────────────────────────────────────

    private void loadQualityMenu() {
        List<Object> defs = new ArrayList<>();
        final String C = "#E1306C";
        int current = localCache.getInt("forceReelQuality", 0);

        defs.add("VIDEO & UPLOAD QUALITY");
        defs.add(Arrays.asList(
                createClickableCard(R.drawable.ic_movie, C,
                        getString(R.string.ig_dialog_quality_force_reels),
                        "Select preferred playback resolution for Reels",
                        null, qualityLabel(current), () -> pickQuality(current)),
                createHollowifySwitch(R.drawable.ic_camera, C,
                        "High Quality Photo Upload (JPEG 100%)",
                        "Forces 100% JPEG/WebP compression quality on story and feed uploads",
                        null, "enableHighQualityStoryUpload"),
                createHollowifySwitch(R.drawable.ic_movie, C,
                        "Unlock 1440p / High FPS Video Upload",
                        "Raises encoder resolution and frame rate caps for sharper video uploads",
                        null, "rexUnlock1440p60FpsUpload"),
                createHollowifySwitch(R.drawable.ic_tune, C,
                        "Boost Video Upload Bitrate (1.75x)",
                        "Increases video encoding bitrate up to 25 Mbps for crisp uploads",
                        null, "rexBoostVideoUploadBitrate")
        ));

        defs.add("VIEWING, DECODER & DATA");
        defs.add(Arrays.asList(
                createHollowifySwitch(R.drawable.ic_palette, C,
                        "Improve Image Viewing (ARGB_8888)",
                        "Uses 32-bit full-resolution bitmap decoding for sharper photos",
                        null, "improveImageViewing"),
                createHollowifySwitch(R.drawable.ic_movie, C,
                        "Disable AV1 Software Decoder",
                        "Forces hardware H.264/HEVC decoding to reduce heat and battery drain",
                        null, "disableAv1Decoder"),
                createHollowifySwitch(R.drawable.ic_eye_off, C,
                        "Disable HDR Screen Flashbang",
                        "Clamps HDR Reels brightness to SDR so bright videos don't blind you",
                        null, "rexDisableHdrFlashbang"),
                createHollowifySwitch(R.drawable.ic_movie, C,
                        "Mobile Data Video Prefetch Blocker",
                        "Stops background video prefetching on cellular data",
                        null, "rexSmartMobileDataPrefetchBlocker")
        ));

        showMenu("Media Quality", defs);
        currentMenu = "quality";
    }

    private void pickQuality(int current) {
        String[] labels = {
                getString(R.string.ig_dialog_quality_auto), getString(R.string.ig_dialog_quality_360),
                getString(R.string.ig_dialog_quality_480), getString(R.string.ig_dialog_quality_720),
                getString(R.string.ig_dialog_quality_1080), getString(R.string.ig_dialog_quality_max)
        };
        int[] values = {0, 360, 480, 720, 1080, Integer.MAX_VALUE};

        int sel = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == current) { sel = i; break; }
        }

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.ig_dialog_quality_force_reels))
                .setSingleChoiceItems(labels, sel, (dialog, which) -> {
                    int value = values[which];
                    saveAndBroadcastInt("forceReelQuality", value);
                    dialog.dismiss();
                    loadQualityMenu();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ── 6. Downloader ────────────────────────────────────────────────────────

    private void loadDownloaderMenu() {
        List<Object> defs = new ArrayList<>();
        final String C = "#E1306C";
        String reelDlMode = localCache.getString("reelDownloadControlMode", FeatureFlags.reelDownloadControlMode);

        defs.add("MEDIA DOWNLOADS");
        defs.add(Arrays.asList(
                createMasterSwitch(getString(R.string.ig_dialog_enable_disable_all), Arrays.asList(
                        "enablePostDownload", "enableStoryDownload", "rexBatchDownloadStoryReel",
                        "enableReelDownload", "enableReelThumbnailDownload", "enableProfileDownload"
                )),
                createSwitch(R.drawable.ic_download, C, getString(R.string.ig_dialog_downloader_posts), "enablePostDownload"),
                createSwitch(R.drawable.ic_download, C, getString(R.string.ig_dialog_downloader_stories), "enableStoryDownload"),
                createHollowifySwitch(R.drawable.ic_download, C,
                        "1-Tap Batch Download Story Reel",
                        "Adds a button in the Story 3-dot menu to download an entire story reel at once",
                        null, "rexBatchDownloadStoryReel"),
                createSwitch(R.drawable.ic_download, C, getString(R.string.ig_dialog_downloader_reels), "enableReelDownload"),
                createClickableCard(R.drawable.ic_tune, C,
                        "Reel Download Trigger Mode",
                        "Choose whether Reels download via 3-dot menu, long-pressing Like, or both",
                        null, reelDlMode, this::pickReelDownloadControlMode),
                createHollowifySwitch(R.drawable.ic_camera, C,
                        "Reel Cover / Thumbnail Download",
                        "Adds quick Reel cover and thumbnail saving support",
                        null, "enableReelThumbnailDownload"),
                createSwitch(R.drawable.ic_download, C, getString(R.string.ig_dialog_downloader_profiles), "enableProfileDownload"),
                createSwitch(R.drawable.ic_link, C, getString(R.string.ig_dialog_downloader_copy_link), "copyMediaLink")
        ));

        defs.add("VOICE, AUDIO, COMMENTS & INSTANTS");
        defs.add(Arrays.asList(
                createHollowifySwitch(R.drawable.ic_download, C,
                        "Voice Note Downloader",
                        "Long-press received Direct voice notes to save .m4a audio locally",
                        null, "hushVoiceDownload"),
                createHollowifySwitch(R.drawable.ic_download, C,
                        "Comment Media Saver",
                        "Long-press GIFs, stickers, or photos in comments to save them",
                        null, "hushCommentMediaSave"),
                createHollowifySwitch(R.drawable.ic_download, C,
                        "Original Audio (.m4a) Extractor",
                        "Captures audio streams from Reels and Stories so you can save .m4a tracks",
                        null, "rexStandaloneAudioDownloader"),
                createSwitch(R.drawable.ic_download, C, getString(R.string.ig_dialog_misc_save_instants), "saveInstants"),
                createSwitch(R.drawable.ic_download, C, getString(R.string.ig_dialog_misc_upload_instants), "uploadInstants"),
                createSwitch(R.drawable.ic_download, C, getString(R.string.ig_dialog_misc_cache_stories), "cacheStories")
        ));

        defs.add(getString(R.string.feat_options));
        defs.add(Arrays.asList(
                createSwitch(R.drawable.ic_folder, C, getString(R.string.ig_dialog_downloader_username_subfolder), "downloaderUsernameFolder"),
                createSwitch(R.drawable.ic_timer, C, getString(R.string.ig_dialog_downloader_add_timestamp), "downloaderAddTimestamp")
        ));

        String customPath = localCache.getString("downloaderCustomPath", "");
        String folderTitle = customPath.isEmpty()
                ? getString(R.string.feat_downloader_set_folder)
                : getString(R.string.feat_downloader_selected, customPath);

        defs.add(getString(R.string.feat_download_folder));
        defs.add(Arrays.asList(
                createClickable(R.drawable.ic_folder, C, folderTitle, this::pickDownloadFolder),
                createClickable(R.drawable.ic_delete, "#FF5A6E", getString(R.string.feat_downloader_reset_folder), this::resetDownloadFolder)
        ));

        showMenu("Downloader", defs);
        currentMenu = "downloader";
    }

    // =========================================================
    // TOOLS ACTIONS & IPC BROADCAST HELPERS
    // =========================================================

    private void saveAndBroadcastString(String key, String value) {
        long syncTs = System.currentTimeMillis();
        SharedPreferences.Editor ed = localCache.edit();
        ed.putString(key, value);
        ed.putLong(CommonUtils.EXTRA_SYNC_TS, syncTs);
        ed.commit();
        makeLocalCacheWorldReadable();
        try {
            java.lang.reflect.Field f = FeatureFlags.class.getDeclaredField(key);
            if (f.getType() == String.class) f.set(null, value);
            else if (f.getType() == double.class) f.setDouble(null, Double.parseDouble(value));
        } catch (Throwable ignored) {}
        sendStringBroadcast(key, value, syncTs);
    }

    private void sendStringBroadcast(String key, String value) {
        sendStringBroadcast(key, value, System.currentTimeMillis());
    }

    private void sendStringBroadcast(String key, String value, long syncTs) {
        Intent b = new Intent(CommonUtils.ACTION_UPDATE_PREF_STRING);
        b.putExtra("key", key);
        b.putExtra("value", value);
        b.putExtra(CommonUtils.EXTRA_SYNC_TS, syncTs);
        CommonUtils.broadcastToInstagram(requireContext(), b);
    }

    private void saveAndBroadcastInt(String key, int value) {
        long syncTs = System.currentTimeMillis();
        SharedPreferences.Editor ed = localCache.edit();
        ed.putInt(key, value);
        ed.putLong(CommonUtils.EXTRA_SYNC_TS, syncTs);
        ed.commit();
        makeLocalCacheWorldReadable();
        try {
            java.lang.reflect.Field f = FeatureFlags.class.getDeclaredField(key);
            if (f.getType() == int.class) f.setInt(null, value);
        } catch (Throwable ignored) {}
        Intent b = new Intent(CommonUtils.ACTION_UPDATE_PREF_INT);
        b.putExtra("key", key);
        b.putExtra("value", value);
        b.putExtra(CommonUtils.EXTRA_SYNC_TS, syncTs);
        CommonUtils.broadcastToInstagram(requireContext(), b);
    }

    private void saveAndBroadcastFloat(String key, float value) {
        long syncTs = System.currentTimeMillis();
        SharedPreferences.Editor ed = localCache.edit();
        ed.putFloat(key, value);
        ed.putLong(CommonUtils.EXTRA_SYNC_TS, syncTs);
        ed.commit();
        makeLocalCacheWorldReadable();
        try {
            java.lang.reflect.Field f = FeatureFlags.class.getDeclaredField(key);
            if (f.getType() == float.class) f.setFloat(null, value);
        } catch (Throwable ignored) {}
        Intent b = new Intent(CommonUtils.ACTION_UPDATE_PREF_FLOAT);
        b.putExtra("key", key);
        b.putExtra("value", value);
        b.putExtra(CommonUtils.EXTRA_SYNC_TS, syncTs);
        CommonUtils.broadcastToInstagram(requireContext(), b);
    }

    private void makeLocalCacheWorldReadable() {
        try {
            java.io.File prefsFile = new java.io.File(
                    requireContext().getApplicationInfo().dataDir + "/shared_prefs/instaeclipse_cache.xml");
            prefsFile.setReadable(true, false);
        } catch (Throwable ignored) {}
    }

    private void pickDownloadFolder() {
        dirPickerLauncher.launch(null);
    }

    private void resetDownloadFolder() {
        long syncTs = System.currentTimeMillis();
        SharedPreferences.Editor editor = localCache.edit();
        editor.remove("pathJustSetLocally");
        editor.putString("downloaderCustomUri", "");
        editor.putString("downloaderCustomPath", "");
        editor.putLong(CommonUtils.EXTRA_SYNC_TS, syncTs);
        editor.commit();
        makeLocalCacheWorldReadable();

        sendStringBroadcast("downloaderCustomUri", "", syncTs);
        sendStringBroadcast("downloaderCustomPath", "", syncTs);

        Toast.makeText(requireContext(), getString(R.string.ig_toast_download_folder_reset), Toast.LENGTH_SHORT).show();

        if ("downloader".equals(currentMenu)) {
            loadDownloaderMenu();
        }
    }

    private void backupSettings() {
        try {
            JSONObject settings = new JSONObject(new JSONObject(SettingsBackupManager.toJson()).getJSONObject("settings").toString());
            Map<String, ?> all = localCache.getAll();
            for (Map.Entry<String, ?> entry : all.entrySet()) {
                String key = entry.getKey();
                if (CommonUtils.EXTRA_SYNC_TS.equals(key) || "pathJustSetLocally".equals(key)) continue;
                Object val = entry.getValue();
                if (val instanceof Boolean || val instanceof Integer
                        || val instanceof Float || val instanceof String) {
                    settings.put(key, val);
                }
            }
            JSONObject root = new JSONObject();
            root.put("version", 2);
            root.put("settings", settings);
            Intent exportIntent = new Intent();
            exportIntent.setComponent(new ComponentName(requireContext(), "me.arshman.igenhancer.mods.devops.config.JsonExportActivity"));
            exportIntent.putExtra("json_content", root.toString(2));
            exportIntent.putExtra("file_name", "instaeclipse_settings.json");
            startActivity(exportIntent);
        } catch (JSONException e) {
            Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void restoreSettings() {
        restoreFileLauncher.launch(new String[]{"application/json"});
    }

    private void restartInstagram() {
        Toast.makeText(requireContext(), getString(R.string.ig_toast_restart_manual), Toast.LENGTH_LONG).show();
    }

    private String resolveInstalledInstagramPackage() {
        android.content.pm.PackageManager pm = requireContext().getPackageManager();
        for (String pkg : CommonUtils.SUPPORTED_PACKAGES) {
            try {
                pm.getPackageInfo(pkg, 0);
                return pkg;
            } catch (Throwable ignored) {}
        }
        return CommonUtils.IG_PACKAGE_NAME;
    }

    private void importDevConfig() {
        Intent importIntent = new Intent();
        importIntent.setComponent(new ComponentName(requireContext(), "me.arshman.igenhancer.mods.devops.config.JsonImportActivity"));
        importIntent.putExtra("target_package", resolveInstalledInstagramPackage());
        startActivity(importIntent);
    }

    private void exportDevConfig() {
        BroadcastReceiver configReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                context.unregisterReceiver(this);
                Activity activity = getActivity();
                if (activity == null || activity.isFinishing()) return;
                String error = intent.getStringExtra("error");
                if (error != null) {
                    Toast.makeText(activity, error, Toast.LENGTH_SHORT).show();
                    return;
                }
                String json = intent.getStringExtra("json_content");
                if (json == null || json.isEmpty()) {
                    Toast.makeText(activity, getString(R.string.export_no_config_data), Toast.LENGTH_SHORT).show();
                    return;
                }
                Intent exportIntent = new Intent();
                exportIntent.setComponent(new ComponentName(activity, "me.arshman.igenhancer.mods.devops.config.JsonExportActivity"));
                exportIntent.putExtra("json_content", json);
                startActivity(exportIntent);
            }
        };
        IntentFilter filter = new IntentFilter("me.arshman.igenhancer.ACTION_SEND_CONFIG");
        if (Build.VERSION.SDK_INT >= 33) {
            requireContext().registerReceiver(configReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            ContextCompat.registerReceiver(requireContext(), configReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        }
        Intent request = new Intent("me.arshman.igenhancer.ACTION_EXPORT_CONFIG");
        CommonUtils.broadcastToInstagram(requireContext(), request);
    }

    private void restoreDefaultConfig() {
        new AlertDialog.Builder(requireContext())
                .setTitle(getString(R.string.ig_dialog_dev_restore_default_config))
                .setMessage(getString(R.string.ig_dialog_dev_restore_default_config_confirm))
                .setPositiveButton(getString(R.string.ig_dialog_yes), (dialog, which) -> {
                    try (InputStream is = requireContext().getAssets().open("default_mc_overrides.json");
                         Scanner scanner = new Scanner(is, "UTF-8").useDelimiter("\\A")) {
                        String json = scanner.hasNext() ? scanner.next() : "";
                        if (json.isEmpty()) {
                            Toast.makeText(requireContext(), getString(R.string.ig_toast_config_import_failed), Toast.LENGTH_SHORT).show();
                            return;
                        }
                        Intent broadcast = new Intent("me.arshman.igenhancer.ACTION_IMPORT_CONFIG");
                        broadcast.putExtra("json_content", json);
                        CommonUtils.broadcastToInstagram(requireContext(), broadcast);
                        Toast.makeText(requireContext(), getString(R.string.ig_toast_default_config_restored), Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(getString(R.string.ig_dialog_cancel), null)
                .show();
    }

    private void showAboutDialog() {
        new AlertDialog.Builder(requireContext())
                .setTitle("IgEnhancer")
                .setMessage("All-in-one Instagram enhancement module.\n\nCreated by @reso7200 & contributors")
                .setPositiveButton("Close", null)
                .show();
    }

    // =========================================================
    // STAGING & LIVE SYNC LOGIC
    // =========================================================

    private void stageChange(String prefKey, boolean isChecked) {
        if (prefKey == null) return;
        long syncTs = System.currentTimeMillis();

        // Persist immediately into companion cache so PrefsSyncProvider & XSharedPreferences
        // ALWAYS see the change right away (even if user switches apps or force-stops IG!)
        localCache.edit()
                .putBoolean(prefKey, isChecked)
                .putLong("_ie_sync_ts", syncTs)
                .commit();
        makeLocalCacheWorldReadable();

        // Update in-memory FeatureFlags
        try {
            java.lang.reflect.Field f = FeatureFlags.class.getDeclaredField(prefKey);
            f.setAccessible(true);
            if (f.getType() == boolean.class) {
                f.setBoolean(null, isChecked);
            }
        } catch (Throwable ignored) {}

        // Broadcast live immediately to running Instagram process(es)
        try {
            Intent intent = new Intent(CommonUtils.ACTION_UPDATE_PREF);
            intent.putExtra("key", prefKey);
            intent.putExtra("value", isChecked);
            intent.putExtra(CommonUtils.EXTRA_SYNC_TS, syncTs);
            CommonUtils.broadcastToInstagram(requireContext(), intent);
        } catch (Throwable ignored) {}

        stagedChanges.remove(prefKey);
        if (fabSave != null) {
            fabSave.hide();
        }
    }

    private void commitStagedChanges() {
        if (stagedChanges.isEmpty()) return;

        SharedPreferences.Editor editor = localCache.edit();
        long syncTs = System.currentTimeMillis();
        editor.putLong(CommonUtils.EXTRA_SYNC_TS, syncTs);
        for (Map.Entry<String, Boolean> entry : stagedChanges.entrySet()) {
            String key = entry.getKey();
            boolean value = entry.getValue();

            editor.putBoolean(key, value);

            Intent intent = new Intent(CommonUtils.ACTION_UPDATE_PREF);
            intent.putExtra("key", key);
            intent.putExtra("value", value);
            intent.putExtra(CommonUtils.EXTRA_SYNC_TS, syncTs);
            CommonUtils.broadcastToInstagram(requireContext(), intent);
        }
        editor.commit();
        makeLocalCacheWorldReadable();
        SettingsManager.saveAllFlags();
        stagedChanges.clear();
        fabSave.hide();
        Toast.makeText(requireContext(), getString(R.string.ig_toast_settings_applied), Toast.LENGTH_SHORT).show();
    }

    private boolean getCurrentState(String prefKey) {
        if (prefKey == null) return false;
        if (stagedChanges.containsKey(prefKey)) return Boolean.TRUE.equals(stagedChanges.get(prefKey));
        if (localCache.contains(prefKey)) {
            return localCache.getBoolean(prefKey, false);
        }
        try {
            java.lang.reflect.Field f = FeatureFlags.class.getDeclaredField(prefKey);
            if (f.getType() == boolean.class) {
                return f.getBoolean(null);
            }
        } catch (Throwable ignored) {}
        return false;
    }

    // =========================================================
    // LIFECYCLE BROADCAST REGISTRATION
    // =========================================================

    @Override
    public void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter("me.arshman.igenhancer.ACTION_SEND_PREFS");
        if (Build.VERSION.SDK_INT >= 33) {
            requireContext().registerReceiver(prefsReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            ContextCompat.registerReceiver(requireContext(), prefsReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        }
        CommonUtils.broadcastToInstagram(requireContext(), new Intent("me.arshman.igenhancer.ACTION_REQUEST_PREFS"));
    }

    @Override
    public void onPause() {
        super.onPause();
        // Auto-commit any pending staged toggles when leaving the tab so user never loses a toggle
        if (!stagedChanges.isEmpty()) {
            commitStagedChanges();
        }
        requireContext().unregisterReceiver(prefsReceiver);
    }
}
