package com.dyahn.flipcover;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

public class WidgetPickerActivity extends Activity {
    public static final String EXTRA_PROVIDER = "provider";
    public static final String EXTRA_LABEL = "label";
    public static final String EXTRA_APP_NAME = "app_name";

    private static final class Entry {
        final AppWidgetProviderInfo info;
        final String label;
        final String appName;
        final String pkg;
        final int priority;

        Entry(AppWidgetProviderInfo info, String label, String appName, String pkg, int priority) {
            this.info = info;
            this.label = label;
            this.appName = appName;
            this.pkg = pkg;
            this.priority = priority;
        }
    }

    private final List<Entry> allEntries = new ArrayList<>();
    private LinearLayout listContainer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        int dp = Math.round(getResources().getDisplayMetrics().density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0A0A0F);
        root.setPadding(16 * dp, 44 * dp, 16 * dp, 16 * dp);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView backBtn = new TextView(this);
        backBtn.setText("←");
        backBtn.setTextColor(Color.WHITE);
        backBtn.setTextSize(22f);
        backBtn.setPadding(0, 0, 14 * dp, 0);
        backBtn.setOnClickListener(v -> finish());
        header.addView(backBtn);

        TextView title = new TextView(this);
        title.setText("커버 화면 위젯 선택 (무제한)");
        title.setTextColor(Color.WHITE);
        title.setTextSize(19f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title);
        root.addView(header);

        EditText search = new EditText(this);
        search.setHint("앱 또는 위젯 검색 (예: Muse, 아바타, 질문 창)");
        search.setHintTextColor(0xFF7A85A0);
        search.setTextColor(Color.WHITE);
        search.setTextSize(14f);
        GradientDrawable searchBg = new GradientDrawable();
        searchBg.setColor(0xFF161A26);
        searchBg.setCornerRadius(12 * dp);
        searchBg.setStroke(dp, 0xFF2B3450);
        search.setBackground(searchBg);
        search.setPadding(14 * dp, 12 * dp, 14 * dp, 12 * dp);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, 14 * dp, 0, 12 * dp);
        root.addView(search, slp);

        ScrollView scroll = new ScrollView(this);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        loadProviders();
        renderList("");

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                renderList(s != null ? s.toString() : "");
            }
            @Override public void afterTextChanged(Editable s) {}
        });
    }

    private void loadProviders() {
        AppWidgetManager awm = AppWidgetManager.getInstance(this);
        PackageManager pm = getPackageManager();
        List<AppWidgetProviderInfo> providers = awm.getInstalledProviders();

        for (AppWidgetProviderInfo info : providers) {
            if (info.provider == null) continue;
            String pkg = info.provider.getPackageName();
            String label = info.loadLabel(pm);
            if (label == null || label.isEmpty()) label = info.provider.getShortClassName();
            String appName = pkg;
            try {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                appName = pm.getApplicationLabel(ai).toString();
            } catch (Exception ignored) {}

            int prio = 100;
            if ("com.facebook.aura".equals(pkg)) prio = 0;
            else if ("com.openai.chatgpt".equals(pkg)) prio = 1;
            else if ("ai.perplexity.app.android".equals(pkg)) prio = 2;

            allEntries.add(new Entry(info, label, appName, pkg, prio));
        }

        allEntries.sort(Comparator
                .comparingInt((Entry e) -> e.priority)
                .thenComparing(e -> e.appName.toLowerCase(Locale.ROOT))
                .thenComparing(e -> e.label.toLowerCase(Locale.ROOT)));
    }

    private void renderList(String query) {
        listContainer.removeAllViews();
        int dp = Math.round(getResources().getDisplayMetrics().density);
        String q = query.trim().toLowerCase(Locale.ROOT);
        PackageManager pm = getPackageManager();

        String lastApp = null;
        for (Entry e : allEntries) {
            if (!q.isEmpty()
                    && !e.appName.toLowerCase(Locale.ROOT).contains(q)
                    && !e.label.toLowerCase(Locale.ROOT).contains(q)
                    && !e.pkg.toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }

            if (!e.appName.equals(lastApp)) {
                lastApp = e.appName;
                TextView section = new TextView(this);
                section.setText(e.priority == 0 ? ("★ " + e.appName + " (추천)") : e.appName);
                section.setTextColor(e.priority == 0 ? 0xFF8AA8FF : 0xFF9AA4BD);
                section.setTextSize(13f);
                section.setTypeface(Typeface.DEFAULT_BOLD);
                section.setPadding(4 * dp, 14 * dp, 4 * dp, 6 * dp);
                listContainer.addView(section);
            }

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(e.priority == 0 ? 0xFF151C32 : 0xFF141722);
            bg.setStroke(dp, e.priority == 0 ? 0xFF3A5298 : 0xFF23293D);
            bg.setCornerRadius(14 * dp);
            card.setBackground(bg);
            card.setPadding(12 * dp, 12 * dp, 12 * dp, 12 * dp);

            ImageView iconView = new ImageView(this);
            Drawable preview = e.info.loadPreviewImage(this, 0);
            if (preview == null) preview = e.info.loadIcon(this, 0);
            if (preview == null) {
                try { preview = pm.getApplicationIcon(e.pkg); } catch (Exception ignored) {}
            }
            iconView.setImageDrawable(preview);
            iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(68 * dp, 44 * dp);
            ilp.setMargins(0, 0, 12 * dp, 0);
            card.addView(iconView, ilp);

            LinearLayout infoCol = new LinearLayout(this);
            infoCol.setOrientation(LinearLayout.VERTICAL);

            TextView nameTv = new TextView(this);
            nameTv.setText(e.label);
            nameTv.setTextColor(Color.WHITE);
            nameTv.setTextSize(15f);
            nameTv.setTypeface(Typeface.DEFAULT_BOLD);
            infoCol.addView(nameTv);

            TextView metaTv = new TextView(this);
            metaTv.setText(e.appName + " · " + e.info.minWidth + "×" + e.info.minHeight + "dp");
            metaTv.setTextColor(0xFF8A95B0);
            metaTv.setTextSize(12f);
            infoCol.addView(metaTv);

            card.addView(infoCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView addBadge = new TextView(this);
            addBadge.setText("추가");
            addBadge.setTextColor(0xFF8AA8FF);
            addBadge.setTextSize(13f);
            addBadge.setTypeface(Typeface.DEFAULT_BOLD);
            addBadge.setPadding(10 * dp, 6 * dp, 4 * dp, 6 * dp);
            card.addView(addBadge);

            card.setOnClickListener(v -> {
                Intent data = new Intent();
                data.putExtra(EXTRA_PROVIDER, e.info.provider.flattenToString());
                data.putExtra(EXTRA_LABEL, e.label);
                data.putExtra(EXTRA_APP_NAME, e.appName);
                setResult(RESULT_OK, data);
                finish();
            });

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.setMargins(0, 0, 0, 8 * dp);
            listContainer.addView(card, clp);
        }
    }
}
