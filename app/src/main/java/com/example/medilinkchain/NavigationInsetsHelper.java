package com.example.medilinkchain;

import android.app.Activity;
import android.content.res.TypedArray;
import android.graphics.Rect;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewGroup;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.drawerlayout.widget.DrawerLayout;

import com.google.android.material.bottomnavigation.BottomNavigationView;

/**
 * NavigationInsetsHelper — Ensures consistent Android 15 (API 35) edge-to-edge
 * status/navigation/cutout/keyboard insets and >= 48dp back-arrow touch targets across
 * every Activity without redesigning existing layouts.
 */
public final class NavigationInsetsHelper {

    private static final int[] BACK_VIEW_IDS = {
            R.id.backBtn,
            R.id.backArrow,
            R.id.btnBack,
            R.id.btnOtpBack,
            R.id.btnBackVerification,
            R.id.btnBackReset
    };

    private static final java.util.Set<View> APPLIED_ROOTS =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    private NavigationInsetsHelper() {}

    /**
     * Applies safe system-bar, display-cutout, and IME insets to an Activity's root view
     * if the layout does not already opt into fitsSystemWindows handling.
     */
    public static void applySystemBarInsets(Activity activity) {
        if (activity == null || activity.getWindow() == null) return;
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null || content.getChildCount() == 0) return;

        View root = content.getChildAt(0);
        if (root == null) return;

        if (!APPLIED_ROOTS.add(root)) {
            ViewCompat.requestApplyInsets(root);
            return;
        }

        // Preserve full-bleed hero gradient on GetStartedActivity while keeping bottom button above nav bar
        if (activity instanceof GetStartedActivity) {
            View scroll = findFirstChild(root);
            View inner = scroll != null ? findFirstChild(scroll) : null;
            View target = inner != null ? inner : root;
            final int baseBottom = target.getPaddingBottom();
            ViewCompat.setOnApplyWindowInsetsListener(target, (v, insets) -> {
                Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), baseBottom + bars.bottom);
                return insets;
            });
            ViewCompat.requestApplyInsets(root);
            return;
        }

        if (root instanceof DrawerLayout) {
            applyDrawerInsets((DrawerLayout) root);
            return;
        }

        // Layouts that already declare android:fitsSystemWindows="true" let Android handle system bars
        if (root.getFitsSystemWindows()) {
            return;
        }

        BottomNavigationView bottomNav = findBottomNavigationView(root);
        if (bottomNav != null) {
            // Apply bottom navigation bar inset only to the BottomNavigationView, and top/side insets to scrollable content
            final int navBaseLeft = bottomNav.getPaddingLeft();
            final int navBaseTop = bottomNav.getPaddingTop();
            final int navBaseRight = bottomNav.getPaddingRight();
            final int navBaseBottom = bottomNav.getPaddingBottom();
            ViewCompat.setOnApplyWindowInsetsListener(bottomNav, (v, insets) -> {
                Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(navBaseLeft, navBaseTop, navBaseRight, navBaseBottom + bars.bottom);
                return insets;
            });

            View primaryChild = findFirstChild(root);
            if (primaryChild != null && primaryChild != bottomNav) {
                final int baseLeft = primaryChild.getPaddingLeft();
                final int baseTop = primaryChild.getPaddingTop();
                final int baseRight = primaryChild.getPaddingRight();
                final int baseBottom = primaryChild.getPaddingBottom();
                ViewCompat.setOnApplyWindowInsetsListener(primaryChild, (v, insets) -> {
                    Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                    Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
                    v.setPadding(
                            baseLeft + bars.left,
                            baseTop + bars.top,
                            baseRight + bars.right,
                            baseBottom + ime.bottom
                    );
                    return insets;
                });
            }
            ViewCompat.requestApplyInsets(root);
            return;
        }

        // Standard screens: apply top/side/bottom+IME padding safely using cached initial padding
        final int baseLeft = root.getPaddingLeft();
        final int baseTop = root.getPaddingTop();
        final int baseRight = root.getPaddingRight();
        final int baseBottom = root.getPaddingBottom();

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            int effectiveBottom = Math.max(sys.bottom, ime.bottom);
            v.setPadding(
                    baseLeft + sys.left,
                    baseTop + sys.top,
                    baseRight + sys.right,
                    baseBottom + effectiveBottom
            );
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(root);
    }

    private static void applyDrawerInsets(DrawerLayout drawer) {
        if (drawer.getChildCount() > 0) {
            View mainContainer = drawer.getChildAt(0);
            BottomNavigationView bottomNav = findBottomNavigationView(mainContainer);
            View scrollView = findFirstChild(mainContainer);

            if (bottomNav != null) {
                final int navBottom = bottomNav.getPaddingBottom();
                ViewCompat.setOnApplyWindowInsetsListener(bottomNav, (v, insets) -> {
                    Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                    v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), navBottom + bars.bottom);
                    return insets;
                });
            }
            if (scrollView != null && scrollView != bottomNav) {
                final int baseLeft = scrollView.getPaddingLeft();
                final int baseTop = scrollView.getPaddingTop();
                final int baseRight = scrollView.getPaddingRight();
                ViewCompat.setOnApplyWindowInsetsListener(scrollView, (v, insets) -> {
                    Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                    v.setPadding(baseLeft + bars.left, baseTop + bars.top, baseRight + bars.right, v.getPaddingBottom());
                    return insets;
                });
            }
        }

        if (drawer.getChildCount() > 1) {
            View drawerPanel = drawer.getChildAt(1);
            final int baseLeft = drawerPanel.getPaddingLeft();
            final int baseTop = drawerPanel.getPaddingTop();
            final int baseRight = drawerPanel.getPaddingRight();
            final int baseBottom = drawerPanel.getPaddingBottom();
            ViewCompat.setOnApplyWindowInsetsListener(drawerPanel, (v, insets) -> {
                Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(baseLeft + bars.left, baseTop + bars.top, baseRight + bars.right, baseBottom + bars.bottom);
                return insets;
            });
        }
        ViewCompat.requestApplyInsets(drawer);
    }

    /**
     * Ensures back-navigation icons are brought to front, have >= 48dp touch area,
     * are clickable/accessible, and delegate to the Activity's back dispatcher if unset.
     */
    public static void ensureBackNavigationSupport(Activity activity) {
        if (activity == null) return;
        final int minTouchPx = Math.round(48f * activity.getResources().getDisplayMetrics().density);

        for (int viewId : BACK_VIEW_IDS) {
            View backView = activity.findViewById(viewId);
            if (backView == null) continue;

            backView.setClickable(true);
            backView.setFocusable(true);
            if (backView.getContentDescription() == null) {
                backView.setContentDescription("Back");
            }
            if (backView.getBackground() == null) {
                TypedArray ta = activity.obtainStyledAttributes(new int[]{android.R.attr.selectableItemBackgroundBorderless});
                try {
                    backView.setBackground(ta.getDrawable(0));
                } finally {
                    ta.recycle();
                }
            }
            backView.bringToFront();

            if (!backView.hasOnClickListeners()) {
                backView.setOnClickListener(v -> {
                    if (activity instanceof androidx.activity.ComponentActivity) {
                        ((androidx.activity.ComponentActivity) activity).getOnBackPressedDispatcher().onBackPressed();
                    } else {
                        activity.finish();
                    }
                });
            }

            if (backView.getParent() instanceof View) {
                View parent = (View) backView.getParent();
                parent.post(() -> {
                    Rect delegateArea = new Rect();
                    backView.getHitRect(delegateArea);
                    int expandX = Math.max(0, (minTouchPx - delegateArea.width()) / 2);
                    int expandY = Math.max(0, (minTouchPx - delegateArea.height()) / 2);
                    if (expandX > 0 || expandY > 0) {
                        delegateArea.inset(-expandX, -expandY);
                        parent.setTouchDelegate(new TouchDelegate(delegateArea, backView));
                    }
                });
            }
        }
    }

    private static View findFirstChild(View root) {
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            if (vg.getChildCount() > 0) {
                return vg.getChildAt(0);
            }
        }
        return null;
    }

    private static BottomNavigationView findBottomNavigationView(View view) {
        if (view instanceof BottomNavigationView) {
            return (BottomNavigationView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                BottomNavigationView found = findBottomNavigationView(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }
}
