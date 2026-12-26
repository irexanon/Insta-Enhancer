package me.arshman.igenhancer.fragments;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import java.util.ArrayList;
import java.util.List;

import me.arshman.igenhancer.MainActivity;
import me.arshman.igenhancer.R;
import me.arshman.igenhancer.utils.core.CommonUtils;
import me.arshman.igenhancer.utils.ui.ExpressiveShapeBadgeView;
import me.arshman.igenhancer.utils.ui.HollowifyOrbCardLayout;

public class HomeFragment extends Fragment {

    private HollowifyOrbCardLayout heroAuroraCard;
    private ExpressiveShapeBadgeView heroMascotBlob;
    private HollowifyOrbCardLayout instagramStatusCard;
    private ExpressiveShapeBadgeView statusHexagonBadge;
    private ImageView instagramLogo;
    private TextView instagramStatusTitle;
    private TextView instagramStatusSubtitle;
    private TextView instagramStatusChip;
    private TextView launchInstagramButton;
    private TextView heroVersionPill;

    private String activePackage;
    private List<String> installedPackages;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_home, container, false);

        heroAuroraCard = view.findViewById(R.id.hero_aurora_card);
        heroMascotBlob = view.findViewById(R.id.hero_mascot_blob);
        heroVersionPill = view.findViewById(R.id.hero_version_pill);

        instagramStatusCard = view.findViewById(R.id.instagram_status_card);
        statusHexagonBadge = view.findViewById(R.id.status_hexagon_badge);
        instagramLogo = view.findViewById(R.id.instagram_logo);
        instagramStatusTitle = view.findViewById(R.id.instagram_status_title);
        instagramStatusSubtitle = view.findViewById(R.id.instagram_status_subtitle);
        instagramStatusChip = view.findViewById(R.id.instagram_status_chip);
        launchInstagramButton = view.findViewById(R.id.launch_instagram_button);

        configureHeroCard();
        bindDynamicVersionLabel();
        wireDashboardActions(view);

        return view;
    }

    private void configureHeroCard() {
        int primaryContainer = ContextCompat.getColor(requireContext(), R.color.ie_primary_container);
        int primary = ContextCompat.getColor(requireContext(), R.color.ie_primary);
        int surfaceLowest = ContextCompat.getColor(requireContext(), R.color.ie_surface_lowest);

        // Sweeping right-side atmospheric orb matching the reference hero card with our lavender primary tint
        int heroOrb = (primary & 0x00FFFFFF) | 0x2B000000;
        heroAuroraCard.configureCard(primaryContainer, heroOrb, 0, false, 0.88f, 0.50f, 0.92f);

        heroMascotBlob.setShapeType(ExpressiveShapeBadgeView.SHAPE_BLOB);
        heroMascotBlob.setFillColor(surfaceLowest);

        statusHexagonBadge.setShapeType(ExpressiveShapeBadgeView.SHAPE_HEXAGON);
    }

    @SuppressLint("SetTextI18n")
    private void bindDynamicVersionLabel() {
        if (heroVersionPill == null || getContext() == null) return;
        try {
            PackageInfo info = requireContext().getPackageManager()
                    .getPackageInfo(requireContext().getPackageName(), 0);
            if (info != null && info.versionName != null) {
                heroVersionPill.setText("v" + info.versionName);
            }
        } catch (Throwable ignored) {
        }
    }

    private void wireDashboardActions(View view) {
        view.findViewById(R.id.hero_chip_telegram).setOnClickListener(
                v -> openLink("https://t.me/InstaEclipse"));

        view.findViewById(R.id.tile_open).setOnClickListener(v -> launchActiveInstagram());
        view.findViewById(R.id.tile_restart).setOnClickListener(v -> openInstagramAppInfo());
        view.findViewById(R.id.tile_logs).setOnClickListener(v -> {
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) getActivity()).openLogs();
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        checkInstagramStatus();
    }

    @SuppressLint("SetTextI18n")
    private void checkInstagramStatus() {
        if (getContext() == null) return;
        PackageManager pm = requireContext().getPackageManager();

        installedPackages = new ArrayList<>();
        for (String pkg : CommonUtils.SUPPORTED_PACKAGES) {
            try {
                pm.getPackageInfo(pkg, 0);
                installedPackages.add(pkg);
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }

        if (installedPackages.isEmpty()) {
            activePackage = null;
            int errorContainer = ContextCompat.getColor(requireContext(), R.color.ie_error_container);
            int errorColor = ContextCompat.getColor(requireContext(), R.color.ie_error);
            int onError = ContextCompat.getColor(requireContext(), R.color.ie_on_error);
            int onErrorContainer = ContextCompat.getColor(requireContext(), R.color.ie_on_error_container);

            int orb = (errorColor & 0x00FFFFFF) | 0x24000000;
            int stroke = (errorColor & 0x00FFFFFF) | 0x3D000000;
            instagramStatusCard.configureCard(errorContainer, orb, stroke, true, 0.90f, 0.20f, 0.88f);

            statusHexagonBadge.setFillColor(errorColor);
            instagramLogo.setImageResource(R.drawable.ic_error);
            instagramLogo.setColorFilter(onError);

            instagramStatusTitle.setText("Instagram Not Installed");
            instagramStatusTitle.setTextColor(onErrorContainer);
            instagramStatusSubtitle.setText("Install Instagram to enable IgEnhancer hooks.");
            instagramStatusSubtitle.setTextColor((onErrorContainer & 0x00FFFFFF) | 0xE0000000);
            instagramStatusChip.setVisibility(View.VISIBLE);
            instagramStatusChip.setText("Tap to download APK");
            instagramStatusChip.setTextColor(onErrorContainer);
            launchInstagramButton.setVisibility(View.GONE);
            instagramStatusCard.setOnClickListener(
                    v -> openLink("https://www.apkmirror.com/uploads/?appcategory=instagram-instagram"));
            return;
        }

        if (activePackage == null || !installedPackages.contains(activePackage)) {
            activePackage = installedPackages.contains(CommonUtils.IG_PACKAGE_NAME)
                    ? CommonUtils.IG_PACKAGE_NAME
                    : installedPackages.get(0);
        }

        int statusBg = ContextCompat.getColor(requireContext(), R.color.ie_surface_container);
        int primary = ContextCompat.getColor(requireContext(), R.color.ie_primary);
        int onPrimary = ContextCompat.getColor(requireContext(), R.color.ie_on_primary);
        int onSurface = ContextCompat.getColor(requireContext(), R.color.ie_on_surface);
        int onSurfaceVar = ContextCompat.getColor(requireContext(), R.color.ie_on_surface_variant);

        int orb = (primary & 0x00FFFFFF) | 0x20000000;
        int stroke = (primary & 0x00FFFFFF) | 0x38000000;
        instagramStatusCard.configureCard(statusBg, orb, stroke, true, 0.90f, 0.20f, 0.88f);

        statusHexagonBadge.setFillColor(primary);
        instagramLogo.setImageResource(R.drawable.ic_check);
        instagramLogo.setColorFilter(onPrimary);

        instagramStatusTitle.setTextColor(onSurface);
        instagramStatusSubtitle.setTextColor(onSurfaceVar);
        instagramStatusChip.setVisibility(View.VISIBLE);
        instagramStatusChip.setTextColor(onSurfaceVar);
        launchInstagramButton.setVisibility(View.VISIBLE);

        if (installedPackages.size() > 1) {
            instagramStatusCard.setOnClickListener(v -> showDetectedVersionsDialog(pm));
        } else {
            instagramStatusCard.setOnClickListener(v -> launchActiveInstagram());
        }

        bindPackageActions(pm, activePackage);
    }

    @SuppressLint("SetTextI18n")
    private void bindPackageActions(PackageManager pm, String pkg) {
        activePackage = pkg;
        String variant = CommonUtils.getVariantLabel(pkg);
        String versionName = "Unknown";
        try {
            versionName = pm.getPackageInfo(pkg, 0).versionName;
        } catch (PackageManager.NameNotFoundException ignored) {
        }

        instagramStatusTitle.setText("Instagram Active");
        instagramStatusSubtitle.setText("v" + versionName + " • Module ready");
        if (installedPackages != null && installedPackages.size() > 1) {
            instagramStatusChip.setText("Variant: " + variant + " • Tap to switch");
            instagramStatusChip.setTextColor(ContextCompat.getColor(requireContext(), R.color.ie_rex_accent));
        } else {
            instagramStatusChip.setText("Variant: " + variant);
            instagramStatusChip.setTextColor(ContextCompat.getColor(requireContext(), R.color.ie_on_surface_variant));
        }
        launchInstagramButton.setOnClickListener(v -> launchActiveInstagram());
    }

    private void launchActiveInstagram() {
        if (getContext() == null) return;
        if (activePackage == null) {
            Toast.makeText(getActivity(), getString(R.string.not_installed_instagram), Toast.LENGTH_SHORT).show();
            return;
        }
        Intent launchIntent = requireContext().getPackageManager().getLaunchIntentForPackage(activePackage);
        if (launchIntent != null) {
            startActivity(launchIntent);
        } else {
            Toast.makeText(getActivity(), getString(R.string.not_installed_instagram), Toast.LENGTH_SHORT).show();
        }
    }

    private void openInstagramAppInfo() {
        if (getContext() == null) return;
        if (activePackage == null) {
            Toast.makeText(getActivity(), getString(R.string.not_installed_instagram), Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        intent.setData(Uri.parse("package:" + activePackage));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    private void showDetectedVersionsDialog(PackageManager pm) {
        String[] labels = new String[installedPackages.size()];
        for (int i = 0; i < installedPackages.size(); i++) {
            String pkg = installedPackages.get(i);
            String version = "?";
            try {
                version = pm.getPackageInfo(pkg, 0).versionName;
            } catch (PackageManager.NameNotFoundException ignored) {
            }
            labels[i] = CommonUtils.getVariantLabel(pkg) + "  —  v" + version;
        }

        int currentIndex = installedPackages.indexOf(activePackage);
        final int[] selectedIndex = {Math.max(0, currentIndex)};

        new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle("Detected Instagram Variants")
                .setSingleChoiceItems(labels, selectedIndex[0], (dialog, which) -> selectedIndex[0] = which)
                .setPositiveButton("Use this", (dialog, which) -> {
                    String chosen = installedPackages.get(selectedIndex[0]);
                    if (!chosen.equals(activePackage)) {
                        bindPackageActions(pm, chosen);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void openLink(String url) {
        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
    }
}
