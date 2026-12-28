package me.arshman.igenhancer;

import android.graphics.Typeface;
import android.os.Bundle;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;

import me.arshman.igenhancer.fragments.FeaturesFragment;
import me.arshman.igenhancer.fragments.HelpFragment;
import me.arshman.igenhancer.fragments.HomeFragment;
import me.arshman.igenhancer.fragments.LoggingFragment;
import me.arshman.igenhancer.utils.log.Logging;

public class MainActivity extends AppCompatActivity {

    public static final int TAB_HOME = 0;
    public static final int TAB_FEATURES = 1;

    private static final String BACKSTACK_LOGS = "logs";
    private static final String BACKSTACK_HELP = "help";
    private static final String STATE_ACTIVE_TAB = "active_tab";

    private int activeTab = TAB_HOME;

    private FrameLayout fragmentContainer;
    private View topAppBarRow;
    private View btnTopBarBack;
    private TextView tvTopBarTitle;
    private View topBarDivider;

    private LinearLayout navTabHome, navTabFeatures;
    private ImageView navIconHome, navIconFeatures;
    private TextView navLabelHome, navLabelFeatures;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        Logging.init(this, "instaeclipse_companion.log");

        setContentView(R.layout.activity_main);

        if (savedInstanceState != null) {
            activeTab = savedInstanceState.getInt(STATE_ACTIVE_TAB, TAB_HOME);
        }

        fragmentContainer = findViewById(R.id.fragment_container);
        topAppBarRow = findViewById(R.id.top_app_bar);
        btnTopBarBack = findViewById(R.id.btn_top_bar_back);
        tvTopBarTitle = findViewById(R.id.tv_top_bar_title);
        topBarDivider = findViewById(R.id.top_bar_divider);

        navTabHome = findViewById(R.id.nav_tab_home);
        navTabFeatures = findViewById(R.id.nav_tab_features);

        navIconHome = findViewById(R.id.nav_icon_home);
        navIconFeatures = findViewById(R.id.nav_icon_features);

        navLabelHome = findViewById(R.id.nav_label_home);
        navLabelFeatures = findViewById(R.id.nav_label_features);

        View bottomNavContainer = findViewById(R.id.bottom_navigation_container);
        View topAppBarLayout = findViewById(R.id.top_app_bar_layout);

        ViewCompat.setOnApplyWindowInsetsListener(topAppBarLayout, (v, insets) -> {
            Insets topInsets = insets.getInsets(
                    WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(0, topInsets.top, 0, 0);
            return insets;
        });

        ViewCompat.setOnApplyWindowInsetsListener(bottomNavContainer, (v, insets) -> {
            Insets navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            v.setPadding(0, 0, 0, navBars.bottom);
            return insets;
        });

        bottomNavContainer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int navHeight = v.getHeight();
            if (navHeight > 0 && fragmentContainer.getPaddingBottom() != navHeight) {
                fragmentContainer.setPadding(0, 0, 0, navHeight);
            }
        });

        btnTopBarBack.setOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        navTabHome.setOnClickListener(v -> navigateToTab(TAB_HOME));
        navTabFeatures.setOnClickListener(v -> navigateToTab(TAB_FEATURES));

        getSupportFragmentManager().addOnBackStackChangedListener(this::syncTopBarForCurrentFragment);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                Fragment current = getSupportFragmentManager().findFragmentById(R.id.fragment_container);
                if (current instanceof FeaturesFragment && ((FeaturesFragment) current).handleBackPress()) {
                    return;
                }
                if (getSupportFragmentManager().getBackStackEntryCount() > 0) {
                    getSupportFragmentManager().popBackStack();
                } else if (activeTab != TAB_HOME) {
                    navigateToTab(TAB_HOME);
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });

        if (savedInstanceState == null) {
            navigateToTab(TAB_HOME);
        } else {
            updateBottomBarSelection(activeTab);
            syncTopBarForCurrentFragment();
        }
    }

    @Override
    protected void onSaveInstanceState(@androidx.annotation.NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_ACTIVE_TAB, activeTab);
    }

    public void navigateToTab(int tab) {
        int resolvedTab = (tab == TAB_FEATURES) ? TAB_FEATURES : TAB_HOME;
        Fragment current = getSupportFragmentManager().findFragmentById(R.id.fragment_container);
        boolean hasBackStack = getSupportFragmentManager().getBackStackEntryCount() > 0;
        if (!hasBackStack && resolvedTab == activeTab) {
            if (resolvedTab == TAB_HOME && current instanceof HomeFragment) {
                return;
            }
            if (resolvedTab == TAB_FEATURES && current instanceof FeaturesFragment) {
                // Re-tapping Features while in a sub-menu returns cleanly to root without destroying fragment
                ((FeaturesFragment) current).returnToRootIfNeeded();
                return;
            }
        }
        activeTab = resolvedTab;
        Fragment target = (activeTab == TAB_FEATURES)
                ? FeaturesFragment.newInstance(0)
                : new HomeFragment();
        replaceRootFragment(target, activeTab);
    }

    public void navigateToFeatures(int initialFeatureTab) {
        activeTab = TAB_FEATURES;
        replaceRootFragment(FeaturesFragment.newInstance(initialFeatureTab), TAB_FEATURES);
    }

    public void openLogs() {
        getSupportFragmentManager()
                .beginTransaction()
                .replace(R.id.fragment_container, new LoggingFragment())
                .addToBackStack(BACKSTACK_LOGS)
                .commit();
        tvTopBarTitle.setText(R.string.logging);
        topAppBarRow.setVisibility(View.VISIBLE);
        topBarDivider.setVisibility(View.VISIBLE);
    }

    public void openHelp() {
        getSupportFragmentManager()
                .beginTransaction()
                .replace(R.id.fragment_container, new HelpFragment())
                .addToBackStack(BACKSTACK_HELP)
                .commit();
        tvTopBarTitle.setText(R.string.help);
        topAppBarRow.setVisibility(View.VISIBLE);
        topBarDivider.setVisibility(View.VISIBLE);
    }

    private void replaceRootFragment(Fragment fragment, int tab) {
        if (getSupportFragmentManager().getBackStackEntryCount() > 0) {
            getSupportFragmentManager().popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE);
        }
        getSupportFragmentManager()
                .beginTransaction()
                .replace(R.id.fragment_container, fragment)
                .commit();
        updateBottomBarSelection(tab);
        topAppBarRow.setVisibility(View.GONE);
        topBarDivider.setVisibility(View.GONE);
    }

    private void syncTopBarForCurrentFragment() {
        FragmentManager fm = getSupportFragmentManager();
        int count = fm.getBackStackEntryCount();
        if (count > 0) {
            String topName = fm.getBackStackEntryAt(count - 1).getName();
            if (BACKSTACK_LOGS.equals(topName)) {
                tvTopBarTitle.setText(R.string.logging);
                topAppBarRow.setVisibility(View.VISIBLE);
                topBarDivider.setVisibility(View.VISIBLE);
                return;
            } else if (BACKSTACK_HELP.equals(topName)) {
                tvTopBarTitle.setText(R.string.help);
                topAppBarRow.setVisibility(View.VISIBLE);
                topBarDivider.setVisibility(View.VISIBLE);
                return;
            }
        }
        topAppBarRow.setVisibility(View.GONE);
        topBarDivider.setVisibility(View.GONE);
    }

    private void updateBottomBarSelection(int selectedTab) {
        styleNavTab(navTabHome, navIconHome, navLabelHome,
                selectedTab == TAB_HOME, R.drawable.ic_home_checked, R.drawable.ic_home);
        styleNavTab(navTabFeatures, navIconFeatures, navLabelFeatures,
                selectedTab == TAB_FEATURES, R.drawable.ic_star_filled, R.drawable.ic_star_outline);
    }

    private void styleNavTab(
            LinearLayout container,
            ImageView icon,
            TextView label,
            boolean isSelected,
            int activeIconRes,
            int inactiveIconRes
    ) {
        int activeColor = ContextCompat.getColor(this, R.color.ie_on_primary_container);
        int inactiveColor = ContextCompat.getColor(this, R.color.ie_on_surface_variant);

        container.setBackgroundResource(
                isSelected ? R.drawable.bg_hollowify_nav_pill_active : R.drawable.bg_hollowify_nav_pill_inactive
        );
        icon.setImageResource(isSelected ? activeIconRes : inactiveIconRes);
        icon.setColorFilter(isSelected ? activeColor : inactiveColor);
        label.setTextColor(isSelected ? activeColor : inactiveColor);
        label.setTypeface(null, isSelected ? Typeface.BOLD : Typeface.NORMAL);
    }
}
