package org.flexstudios.notes.plus;

import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.widget.NestedScrollView;

import java.util.ArrayList;
import java.util.List;

/**
 * A settings screen in categories, as the phone's own settings are: a list of them, each opening its
 * page; on a tablet (600 dp and wider) the list stays at the side. The pages are the layout's own
 * groups inside {@code settingsScroll}, so what is in them works as if it were one long screen.
 */
final class SettingsPages {

    private static final String STATE = "settings_page";
    /** Opens a settings screen on one category: its page's view id. */
    static final String EXTRA_PAGE = "settings_page";

    private static final class Page {
        View body, row;
        String title;
        boolean available = true;
    }

    private final AppCompatActivity activity;
    private final Toolbar toolbar;
    private final NestedScrollView scroll, navScroll;
    private final LinearLayout nav;
    private final TextView heading;
    private final boolean wide;
    private final List<Page> pages = new ArrayList<>();
    private Page open;
    private final OnBackPressedCallback toList = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            show(null);
        }
    };

    SettingsPages(AppCompatActivity activity, Toolbar toolbar) {
        this.activity = activity;
        this.toolbar = toolbar;
        wide = activity.getResources().getConfiguration().screenWidthDp >= 600;
        scroll = activity.findViewById(R.id.settingsScroll);
        nav = new LinearLayout(activity);
        nav.setOrientation(LinearLayout.VERTICAL);
        nav.setPadding(dp(12), dp(8), dp(12), dp(48));
        navScroll = new NestedScrollView(activity);
        navScroll.addView(nav);

        // The list and the pages share the space the pages had.
        ViewGroup parent = (ViewGroup) scroll.getParent();
        int at = parent.indexOfChild(scroll);
        ViewGroup.LayoutParams space = scroll.getLayoutParams();
        parent.removeView(scroll);
        LinearLayout both = new LinearLayout(activity);
        both.addView(navScroll, new LinearLayout.LayoutParams(wide ? dp(300) : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        both.addView(scroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        parent.addView(both, at, space);

        heading = new TextView(activity);
        heading.setTextSize(24);
        heading.setTextColor(activity.getColor(R.color.text_primary));
        heading.setPadding(dp(32), dp(16), dp(32), dp(16));
        heading.setVisibility(wide ? View.VISIBLE : View.GONE);
        ViewGroup column = (ViewGroup) scroll.getChildAt(0);
        column.addView(heading, 0);
        if (!wide) column.setPadding(0, dp(8), 0, column.getPaddingBottom());

        activity.getOnBackPressedDispatcher().addCallback(activity, toList);
        toolbar.setNavigationOnClickListener(v -> back());
    }

    /** The arrow: a page goes back to the list, the list closes the screen. */
    void back() {
        activity.getOnBackPressedDispatcher().onBackPressed();
    }

    void add(int body, String title, String subtitle, int icon, int color) {
        Page p = new Page();
        p.body = activity.findViewById(body);
        p.title = title;
        p.row = LayoutInflater.from(activity).inflate(R.layout.item_settings_category, nav, false);
        ImageView tile = p.row.findViewById(R.id.categoryIcon);
        tile.setImageResource(icon);
        tile.setBackgroundTintList(ColorStateList.valueOf(activity.getColor(color)));
        ((TextView) p.row.findViewById(R.id.categoryTitle)).setText(title);
        ((TextView) p.row.findViewById(R.id.categorySubtitle)).setText(subtitle);
        p.row.findViewById(R.id.categoryChevron).setVisibility(wide ? View.GONE : View.VISIBLE);
        p.row.setOnClickListener(v -> {
            show(p);
            scroll.scrollTo(0, 0);
        });
        nav.addView(p.row);
        pages.add(p);
    }

    /** After the last {@link #add}: the page that was open, the one asked for, or the list. */
    void start(Bundle state) {
        int wanted = state != null ? state.getInt(STATE, 0) : activity.getIntent().getIntExtra(EXTRA_PAGE, 0);
        show(find(wanted));
    }

    void save(Bundle state) {
        state.putInt(STATE, open == null ? 0 : open.body.getId());
    }

    /** A category that doesn't apply (signed out, or not the main vault) isn't listed. */
    void setAvailable(int body, boolean available) {
        Page p = find(body);
        p.available = available;
        p.row.setVisibility(available ? View.VISIBLE : View.GONE);
        if (!available && open == p) show(null);
    }

    void setSubtitle(int body, String text) {
        ((TextView) find(body).row.findViewById(R.id.categorySubtitle)).setText(text);
    }

    private Page find(int body) {
        for (Page p : pages) if (p.body.getId() == body) return p;
        return null;
    }

    private void show(Page page) {
        if (page == null && wide) page = pages.get(0);
        open = page;
        for (Page p : pages) {
            p.body.setVisibility(p == page ? View.VISIBLE : View.GONE);
            if (!wide) continue;
            GradientDrawable on = new GradientDrawable();
            on.setCornerRadius(dp(12));
            on.setColor(p == page ? activity.getColor(R.color.app_surface) : 0);
            p.row.setBackground(on);
        }
        heading.setText(page == null ? "" : page.title);
        toolbar.setTitle(page == null || wide ? "Settings" : page.title);
        navScroll.setVisibility(wide || page == null ? View.VISIBLE : View.GONE);
        scroll.setVisibility(page == null ? View.GONE : View.VISIBLE);
        toList.setEnabled(!wide && page != null);
    }

    private int dp(int v) {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }
}
