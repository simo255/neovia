package com.gathin.tvhome;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.ProgressBar;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import org.json.JSONObject;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.HashMap;
import java.util.Map;

/** Nuvio Continue, Library, synced addon catalogs, and public discovery share one remote-friendly shelf. */
final class RecommendationsShelf {
    private static final long TAB_SWITCH_DEBOUNCE_MS = 120;
    private static final long TAB_FOCUS_REFRESH_MS = 700;
    private static final android.view.animation.Interpolator FOCUS_INTERPOLATOR = new android.view.animation.DecelerateInterpolator(1.5f);
    private final Runnable focusRefresh = () -> refresh(AccountRefresh.Trigger.FOREGROUND, false);
    private Runnable pendingTabSwitch;
    private int selectedPreviewPos = -1;
    private static final int TV = CatalogSource.TV;
    private final Activity activity;
    private final FrameLayout host;
    private final RecommendationRepository repository;
    private final TvCatalog tv;
    private final NuvioResume nuvio;
    private final RatingService ratings;
    private Runnable ratingRequest, artworkRequest;
    private final Map<String, NuvioProgress.Item> resumeItems = new HashMap<>();
    private final Map<String, TvProgram> tvPrograms = new HashMap<>();
    private final Runnable focusDock, focusTop;
    private final TextView status, movieTab, showTab, refreshTab, accountTab;
    private final TextView[] sources = new TextView[CatalogSource.COUNT];
    private final List<TextView> controls = new ArrayList<>();
    private final RecyclerView list;
    private final Posters adapter = new Posters();
    private final Typeface font;
    private final boolean refined, animations, reducedMotion;
    private final int dialogTheme;
    private final LinearLayout emptyPanel;
    private final TextView emptyMessage;
    private final CinemaPreview preview;
    private ImageView heroArtwork;
    private CinemaBackdrop cinemaBackdrop;
    private int lastFocusedCard;
    private String lastFocusedKey = "";
    private boolean returningFromItem;
    private int pendingRestorePosition = -1;
    private String pendingRestoreKey = "";
    private boolean pendingRestoreFocus;
    private boolean showSeries, dockVisible = true, enabled;
    private boolean fitsAboveDock = true;
    private float lastDockTop;
    private int source, pendingFocus = -1;
    private String syncStatus = "";
    private boolean catalogReady;
    private boolean catalogEmpty, tvResume, nuvioUpcoming, tvEnabled;
    private String tvChannel;
    private List<CatalogItem> movies = new ArrayList<>(), shows = new ArrayList<>();
    private final int[] sourceNames = {R.string.reco_for_you, R.string.reco_watchlist, R.string.reco_trending, R.string.reco_tv, 0, R.string.reco_recent, R.string.nuvio_resume};

    RecommendationsShelf(Activity activity, FrameLayout host, Runnable focusDock, Runnable focusTop, boolean refined, boolean animations, boolean reducedMotion) {
        this.activity = activity; this.host = host; this.focusDock = focusDock; this.focusTop = focusTop;
        this.refined = refined;
        this.animations = animations; this.reducedMotion = reducedMotion;
        dialogTheme = refined ? R.style.Theme_TvHome_Dialog_Nocturne : R.style.Theme_TvHome_Dialog;
        if (refined) host.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (lastDockTop > 0 && (t != ot || b != ob)) fitAboveDock(lastDockTop);
        });
        font = activity.getResources().getFont(R.font.outfit);
        repository = new RecommendationRepository(activity);
        repository.posterTarget(dp(136), dp(204));
        tv = new TvCatalog(activity);
        nuvio = new NuvioResume(activity);
        ratings = new RatingService(activity);
        if (repository.enhanced()) {
            sourceNames[CatalogSource.RECENT] = R.string.reco_discover;
        }
        nuvio.observeViewing(repository::observe);
        nuvio.observeAddons(repository::setNuvioAddons);
        enabled = activity.getSharedPreferences("recommendations", 0).getBoolean("enabled", true);
        showSeries = activity.getSharedPreferences("recommendations", 0).getBoolean("series", false);
        tvResume = activity.getSharedPreferences("recommendations", 0).getBoolean("tv_resume", false);
        tvEnabled = activity.getSharedPreferences("recommendations", 0).getBoolean("tv_enabled", false);
        nuvioUpcoming = activity.getSharedPreferences("recommendations", 0).getBoolean("nuvio_upcoming", false);
        tvChannel = activity.getSharedPreferences("recommendations", 0).getString("tv_channel", "");
        source = CatalogSource.restore(activity.getSharedPreferences("recommendations", 0).getInt("source", CatalogSource.CONTINUE));
        if (source == TV && !tvEnabled) source = CatalogSource.CONTINUE;
        LinearLayout panel = new LinearLayout(activity); panel.setOrientation(LinearLayout.VERTICAL);
        host.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout header = new LinearLayout(activity); header.setGravity(Gravity.CENTER_VERTICAL);
        int[] sourceIds = {R.id.recommendation_for_you, R.id.recommendation_watchlist, R.id.recommendation_trending, R.id.recommendation_tv, 0, R.id.recommendation_recent, R.id.recommendation_nuvio};
        for (int i : CatalogSource.displayOrder()) {
            final int index = i;
            sources[i] = button(sourceNames[i]); sources[i].setId(sourceIds[i]);
            if (refined) {
                HomeAppearance.control(sources[i], true, 0xFFF0C674);
                sources[i].setTextSize(14);
                sources[i].setPadding(dp(12), 0, dp(12), 0);
                LinearLayout.LayoutParams tabParams = (LinearLayout.LayoutParams) sources[i].getLayoutParams();
                tabParams.height = dp(34);
                tabParams.rightMargin = dp(2);
                sources[i].setLayoutParams(tabParams);
                if (i == CatalogSource.NUVIO_CATALOGS) sources[i].setText(R.string.cinema_for_you);
            }
            if (i == TV && !tvEnabled) sources[i].setVisibility(View.GONE);
            sources[i].setOnClickListener(v -> source(index, true));
            header.addView(sources[i]);
        }
        LinearLayout filters = header;
        filters.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1));
        movieTab = button(R.string.reco_movies); showTab = button(R.string.reco_shows);
        movieTab.setId(R.id.recommendation_movies); showTab.setId(R.id.recommendation_shows);
        movieTab.setOnClickListener(v -> { if (source == TV) channelMenu(); else category(false); });
        showTab.setOnClickListener(v -> category(true));
        LinearLayout categorySwitch = refined ? new LinearLayout(activity) : null;
        if (refined) {
            // Sleek segmented toggle docked on the right side of the navigation row.
            categorySwitch.setGravity(Gravity.CENTER_VERTICAL);
            categorySwitch.setPadding(dp(3), dp(3), dp(3), dp(3));
            categorySwitch.setBackground(HomeAppearance.surface(dp(18), 0x4D0D1219, dp(1), 0x2EFFFFFF));
            for (TextView choice : new TextView[]{movieTab, showTab}) {
                choice.setTextSize(13);
                LinearLayout.LayoutParams choiceParams = new LinearLayout.LayoutParams(-2, dp(28));
                choiceParams.rightMargin = choice == movieTab ? dp(2) : 0;
                choice.setLayoutParams(choiceParams);
                choice.setPadding(dp(14), 0, dp(14), 0);
                choice.setBackground(categoryBackground());
                choice.setOnFocusChangeListener((view, focused) -> {
                    choice.setTextColor(categoryColor(choice, focused));
                    view.animate().cancel();
                    float scale = focused && animations && !reducedMotion ? 1.03f : 1f;
                    if (animations && !reducedMotion) view.animate().scaleX(scale).scaleY(scale).setDuration(110).start();
                    else { view.setScaleX(1f); view.setScaleY(1f); }
                });
                categorySwitch.addView(choice);
            }
            LinearLayout.LayoutParams switchParams = new LinearLayout.LayoutParams(-2, -2);
            switchParams.rightMargin = dp(4);
            header.addView(categorySwitch, switchParams);
        } else { filters.addView(movieTab); filters.addView(showTab); }
        refreshTab = button(R.string.reco_refresh); refreshTab.setId(R.id.recommendation_refresh);
        refreshTab.setOnClickListener(v -> refresh(AccountRefresh.Trigger.FORCE, true)); filters.addView(refreshTab);
        accountTab = button(R.string.nuvio_connect); accountTab.setId(R.id.nuvio_account);
        accountTab.setOnClickListener(v -> nuvio.connect());
        if (!refined) filters.addView(accountTab);
        if (refined) refreshTab.setVisibility(View.GONE);
        if (refined) {
            LinearLayout.LayoutParams headerParams = new LinearLayout.LayoutParams(-1, -2);
            headerParams.bottomMargin = dp(4);
            panel.addView(header, headerParams);
        } else {
            HorizontalScrollView headerScroll = new HorizontalScrollView(activity);
            headerScroll.setFillViewport(true); headerScroll.setHorizontalScrollBarEnabled(false);
            headerScroll.setFocusable(false);
            headerScroll.addView(header, new ViewGroup.LayoutParams(-2, -2));
            panel.addView(headerScroll, new LinearLayout.LayoutParams(-1, -2));
        }
        status = text("", refined ? 14 : 11, refined ? HomeAppearance.MUTED : 0xFFA6ADB8); status.setId(R.id.recommendation_status);
        if (refined) {
            status.setSingleLine(true); status.setEllipsize(TextUtils.TruncateAt.END);
            status.setPadding(dp(4), 0, dp(4), 0);
        }
        panel.addView(status, new LinearLayout.LayoutParams(-1, dp(refined ? 32 : 23)));
        if (refined) status.setVisibility(View.GONE);
        list = new RecyclerView(activity); list.setId(R.id.recommendation_list);
        list.setLayoutManager(new LinearLayoutManager(activity, RecyclerView.HORIZONTAL, false));
        list.setHasFixedSize(true);
        list.setItemViewCacheSize(4);
        // A full strip exceeds RecyclerView's default pool of five cards. Keep enough
        // holders to switch catalogs without recreating the remaining visible cards.
        list.getRecycledViewPool().setMaxRecycledViews(0, 12);
        list.setItemAnimator(null); list.setClipToPadding(false); list.setClipChildren(false);
        list.setPadding(dp(4), dp(6), dp(8), dp(5)); list.setAdapter(adapter);
        list.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
            @Override public void onChildViewAttachedToWindow(@NonNull View view) {
                if (list.getChildAdapterPosition(view) == pendingFocus) list.post(RecommendationsShelf.this::focusPending);
            }
            @Override public void onChildViewDetachedFromWindow(@NonNull View view) { }
        });
        FrameLayout content = new FrameLayout(activity);
        preview = refined ? new CinemaPreview(activity) : null;
        if (preview != null) preview.motion(animations, reducedMotion);
        if (refined) {
            LinearLayout cinema = new LinearLayout(activity); cinema.setOrientation(LinearLayout.VERTICAL);
            FrameLayout hero = new FrameLayout(activity);
            heroArtwork = new ImageView(activity);
            heroArtwork.setScaleType(ImageView.ScaleType.CENTER_CROP);
            heroArtwork.setAlpha(0.60f);
            FrameLayout.LayoutParams artworkParams = new FrameLayout.LayoutParams(1, -1, Gravity.END);
            hero.addView(heroArtwork, artworkParams);
            View shade = new View(activity);
            shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{0xD9090C10, 0xBB090C10, 0x22090C10}));
            hero.addView(shade, new FrameLayout.LayoutParams(-1, -1));
            FrameLayout.LayoutParams previewParams = new FrameLayout.LayoutParams(1, -1, Gravity.START);
            hero.addView(preview, previewParams);
            hero.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                int width = r - l;
                FrameLayout.LayoutParams text = (FrameLayout.LayoutParams) preview.getLayoutParams();
                int textWidth = Math.max(1, width * 66 / 100);
                if (heroArtwork.getParent() == hero) {
                    FrameLayout.LayoutParams art = (FrameLayout.LayoutParams) heroArtwork.getLayoutParams();
                    int artWidth = Math.max(1, width * 45 / 100);
                    if (art.width != artWidth) { art.width = artWidth; heroArtwork.setLayoutParams(art); }
                }
                if (text.width != textWidth) { text.width = textWidth; preview.setLayoutParams(text); }
            });
            cinema.addView(hero, new LinearLayout.LayoutParams(-1, 0, 1));
            cinema.addView(list, new LinearLayout.LayoutParams(-1, dp(200)));
            content.addView(cinema, new FrameLayout.LayoutParams(-1, -1));
        } else content.addView(list, new FrameLayout.LayoutParams(-1, -1));
        emptyPanel = new LinearLayout(activity); emptyPanel.setOrientation(LinearLayout.VERTICAL);
        emptyPanel.setGravity(Gravity.CENTER); emptyPanel.setPadding(dp(32), dp(12), dp(32), dp(12));
        emptyMessage = text("", 18, HomeAppearance.MUTED); emptyMessage.setGravity(Gravity.CENTER);
        emptyMessage.setMaxLines(4); emptyMessage.setEllipsize(TextUtils.TruncateAt.END);
        emptyPanel.addView(emptyMessage, new LinearLayout.LayoutParams(-1, -2));
        if (refined) {
            LinearLayout.LayoutParams connectParams = (LinearLayout.LayoutParams) accountTab.getLayoutParams();
            connectParams.topMargin = dp(18);
            emptyPanel.addView(accountTab, connectParams);
        }
        emptyPanel.setVisibility(View.GONE);
        content.addView(emptyPanel, new FrameLayout.LayoutParams(-1, -1));
        panel.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        repository.onHydrated(() -> {
            updateEnhancedLabel();
            updateVisibility();
            render();
        });
        repository.listen(changedSource -> {
            updateEnhancedLabel();
            if (changedSource == source) render();
        });
        tv.listen(() -> { if (source == TV) render(); });
        nuvio.listen(() -> {
            if (source == CatalogSource.CONTINUE || source == CatalogSource.LIBRARY || source == CatalogSource.NUVIO_CATALOGS) {
                paintTabs();
                render();
            } else if (CatalogSource.networkFeed(source)) {
                render();
            }
        });
        if (refined) {
            for (int index : CatalogSource.displayOrder()) activateOnFocus(sources[index], () -> {
                if (source == index) return;
                if (pendingTabSwitch != null) host.removeCallbacks(pendingTabSwitch);
                pendingTabSwitch = () -> {
                    pendingTabSwitch = null;
                    if (source == index) return;
                    source(index, false);
                    // Wait for the user to settle on a tab before starting a network read.
                    host.removeCallbacks(focusRefresh);
                    host.postDelayed(focusRefresh, TAB_FOCUS_REFRESH_MS);
                };
                host.postDelayed(pendingTabSwitch, TAB_SWITCH_DEBOUNCE_MS);
            });
        }
        source(source, false);
    }
    private int categoryColor(TextView choice, boolean focused) {
        return choice.isSelected() ? 0xFF0B0E13 : focused ? 0xFFFFFFFF : 0xFFB0BAC8;
    }
    private StateListDrawable categoryBackground() {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused, android.R.attr.state_selected},
                HomeAppearance.surface(dp(14), 0xFFFFFFFF, dp(1.5f), 0xFFF0C674));
        states.addState(new int[]{android.R.attr.state_focused},
                HomeAppearance.surface(dp(14), 0x38FFFFFF, dp(1.5f), 0xCCFFFFFF));
        states.addState(new int[]{android.R.attr.state_selected},
                HomeAppearance.surface(dp(14), 0xE6F4F1EA, 0, 0));
        states.addState(new int[]{}, HomeAppearance.surface(dp(14), 0, 0, 0));
        return states;
    }
    private void activateOnFocus(TextView tab, Runnable activate) {
        tab.setOnFocusChangeListener((v, focused) -> { if (focused) activate.run(); });
        tab.setOnHoverListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_HOVER_ENTER) {
                activate.run();
                v.requestFocus();
            }
            return false;
        });
    }
    private int dp(float value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }
    private TextView text(String value, int size, int color) {
        TextView view = new TextView(activity); view.setText(value); view.setTextSize(size);
        view.setTextColor(color); view.setTypeface(font);
        if (Build.VERSION.SDK_INT >= 28) view.setFontVariationSettings("'wght' 450");
        view.setGravity(Gravity.CENTER_VERTICAL); return view;
    }
    private TextView button(int label) {
        TextView view = text(activity.getString(label), refined ? 14 : 12, Color.WHITE);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(refined ? 38 : 32)); params.rightMargin = dp(8);
        view.setLayoutParams(params); view.setPadding(dp(12), 0, dp(12), 0);
        view.setFocusable(true); view.setClickable(true); view.setGravity(Gravity.CENTER);
        view.setBackgroundResource(R.drawable.pill_bg); view.setTextColor(buttonColors(Color.WHITE));
        if (refined) HomeAppearance.control(view, false);
        controls.add(view);
        view.setOnKeyListener((v, key, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (adapter.getItemCount() == 0) {
                    if (refined && v != accountTab && accountTab.isShown()) accountTab.requestFocus();
                    else focusDock.run();
                } else focusCard(0);
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_UP) {
                if (refined && v == accountTab) sources[source].requestFocus();
                else focusTop.run();
                return true;
            }
            int index = controls.indexOf(v);
            if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                int step = key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
                for (int next = index + step; next >= 0 && next < controls.size(); next += step)
                    if (controls.get(next).isShown() && (!refined || controls.get(next) != accountTab)) {
                        controls.get(next).requestFocus(); return true;
                    }
                return true;
            }
            return false;
        });
        return view;
    }
    private void updateEnhancedLabel() {
        int label = repository.enhanced() ? R.string.reco_discover : R.string.reco_recent;
        if (sourceNames[CatalogSource.RECENT] != label) {
            sourceNames[CatalogSource.RECENT] = label;
            if (sources[CatalogSource.RECENT] != null) sources[CatalogSource.RECENT].setText(label);
        }
    }
    private void source(int selected, boolean refresh) {
        if (pendingTabSwitch != null) { host.removeCallbacks(pendingTabSwitch); pendingTabSwitch = null; }
        if (source == CatalogSource.CONTINUE && selected != source) nuvio.pause();
        source = selected; pendingFocus = -1; lastFocusedCard = 0; lastFocusedKey = ""; selectedPreviewPos = -1;
        clearPendingRestore();
        activity.getSharedPreferences("recommendations", 0).edit().putInt("source", source).apply();
        for (int i : CatalogSource.displayOrder()) {
            if (refined) sources[i].setSelected(i == source);
            else sources[i].setTextColor(buttonColors(i == source ? 0xFF9CB7FF : 0xFFA6ADB8));
        }
        paintTabs(); render(); list.scrollToPosition(0);
        if (refresh) { host.removeCallbacks(focusRefresh); refresh(AccountRefresh.Trigger.FOREGROUND, true); }
    }
    private void category(boolean series) {
        pendingFocus = -1; lastFocusedCard = 0; lastFocusedKey = "";
        clearPendingRestore();
        if (source == TV) {
            tvResume = series;
            activity.getSharedPreferences("recommendations", 0).edit().putBoolean("tv_resume", series).apply();
        } else if (source == CatalogSource.CONTINUE) {
            nuvioUpcoming = series;
            activity.getSharedPreferences("recommendations", 0).edit().putBoolean("nuvio_upcoming", series).apply();
        } else {
            showSeries = series;
            activity.getSharedPreferences("recommendations", 0).edit().putBoolean("series", series).apply();
        }
        paintTabs();
        render(); list.scrollToPosition(0);
    }
    private boolean secondary() { return source == TV ? tvResume : source == CatalogSource.CONTINUE ? nuvioUpcoming : showSeries; }
    private boolean nuvioAccountSource() {
        return source == CatalogSource.CONTINUE || source == CatalogSource.LIBRARY || source == CatalogSource.NUVIO_CATALOGS;
    }
    private void paintTabs() {
        movieTab.setText(source == TV ? R.string.reco_tv_channels : source == CatalogSource.CONTINUE ? R.string.nuvio_in_progress : R.string.reco_movies);
        showTab.setText(source == TV ? R.string.reco_tv_resume : source == CatalogSource.CONTINUE ? R.string.nuvio_upcoming : R.string.reco_shows);
        accountTab.setVisibility(nuvioAccountSource() && (!refined || !nuvio.connected()) ? View.VISIBLE : View.GONE);
        accountTab.setText(nuvio.connected() ? R.string.nuvio_disconnect : R.string.nuvio_connect);
        refreshTab.setText(R.string.reco_refresh);
        if (refined) {
            movieTab.setSelected(!secondary()); showTab.setSelected(secondary());
            movieTab.setTextColor(categoryColor(movieTab, movieTab.hasFocus()));
            showTab.setTextColor(categoryColor(showTab, showTab.hasFocus()));
        } else {
            movieTab.setTextColor(buttonColors(secondary() ? 0xFFA6ADB8 : 0xFF9CB7FF));
            showTab.setTextColor(buttonColors(secondary() ? 0xFF9CB7FF : 0xFFA6ADB8));
        }
    }
    private void refresh(AccountRefresh.Trigger trigger, boolean interactive) {
        repository.retryFeedbackSync();
        boolean force = trigger == AccountRefresh.Trigger.FORCE;
        if (source == CatalogSource.CONTINUE || source == CatalogSource.LIBRARY) {
            if (interactive && !nuvio.connected() && !nuvio.sessionPending) nuvio.connect(); else nuvio.refresh(trigger);
            return;
        }
        if (source == CatalogSource.NUVIO_CATALOGS) {
            if (interactive && !nuvio.connected() && !nuvio.sessionPending) { nuvio.connect(); return; }
            nuvio.refresh(trigger);
            repository.refresh(source, force);
            return;
        }
        if (source != TV) {
            nuvio.refresh(trigger);
            repository.refresh(source, force);
            return;
        }
        if (!tv.permitted() && interactive) activity.requestPermissions(new String[]{TvCatalog.PERMISSION}, TvCatalog.REQUEST_PERMISSION);
        tv.refresh(force);
    }
    private void channelMenu() {
        if (!tv.permitted()) { refresh(AccountRefresh.Trigger.FORCE, true); return; }
        List<TvCatalog.Channel> available = new ArrayList<>(tv.channels);
        String[] labels = new String[available.size() + 1]; labels[0] = activity.getString(R.string.reco_tv_all);
        int selected = 0;
        for (int i = 0; i < available.size(); i++) {
            labels[i + 1] = available.get(i).label;
            if (available.get(i).key.equals(tvChannel)) selected = i + 1;
        }
        new AlertDialog.Builder(activity, dialogTheme).setTitle(R.string.reco_tv_channels)
                .setSingleChoiceItems(labels, selected, (dialog, choice) -> {
                    tvChannel = choice == 0 ? "" : available.get(choice - 1).key;
                    activity.getSharedPreferences("recommendations", 0).edit().putString("tv_channel", tvChannel).apply();
                    category(false); dialog.dismiss(); focusCard(0);
                }).setNegativeButton(R.string.done, null).show();
    }
    private void render() {
        if (source == CatalogSource.CONTINUE) { renderNuvioContinue(); return; }
        if (source == CatalogSource.LIBRARY) { renderNuvioLibrary(); return; }
        if (source == TV) { renderTv(); return; }
        RecommendationRepository.Feed feed = repository.feed(source, showSeries);
        movies = feed.movies;
        shows = feed.shows;
        String provider = activity.getString(source == CatalogSource.RECENT
                ? (RecommendationRepository.hasTmdb(feed) ? R.string.reco_provider_recent_tmdb : R.string.reco_provider_recent)
                : source == CatalogSource.NUVIO_CATALOGS ? R.string.reco_provider_for_you
                : source == CatalogSource.LIBRARY ? R.string.reco_provider_watchlist : R.string.reco_provider_trending);
        if (repository.learned() && (source == CatalogSource.NUVIO_CATALOGS || source == CatalogSource.RECENT)) provider += " · " + activity.getString(R.string.reco_taste_label);
        if (source == CatalogSource.NUVIO_CATALOGS && !nuvio.connected()) {
            syncStatus = activity.getString(nuvio.expired ? R.string.nuvio_session_expired : R.string.nuvio_setup);
        } else if (source == CatalogSource.NUVIO_CATALOGS && !repository.hasNuvioAddons()) {
            syncStatus = nuvio.loading ? activity.getString(R.string.reco_feed_loading, provider)
                    : activity.getString(R.string.nuvio_addons_empty);
        } else if (!CatalogSource.publicFeed(source) && !repository.configured()) {
            syncStatus = activity.getString(R.string.reco_setup);
        } else if (feed.loading) {
            syncStatus = activity.getString(R.string.reco_feed_loading, provider);
        } else if (feed.error != 0) {
            syncStatus = activity.getString(feed.syncedAt > 0 ? R.string.reco_feed_cached : R.string.reco_feed_error, provider);
        } else if (feed.syncedAt > 0) {
            syncStatus = activity.getString(R.string.reco_feed_synced, provider,
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(feed.syncedAt)));
        } else {
            syncStatus = provider;
        }
        catalogReady = feed.syncedAt > 0 && feed.error == 0 && !feed.loading;
        catalogEmpty = (showSeries ? shows : movies).isEmpty();
        if (!list.hasFocus()) updateStatus();
        adapter.replace(showSeries ? shows : movies); updateVisibility();
    }
    private void renderNuvioLibrary() {
        movies = nuvio.library(false);
        shows = nuvio.library(true);
        String provider = activity.getString(R.string.reco_provider_watchlist);
        if (nuvio.sessionPending) syncStatus = activity.getString(R.string.reco_feed_loading, "Nuvio");
        else if (!nuvio.connected()) syncStatus = activity.getString(nuvio.expired ? R.string.nuvio_session_expired : R.string.nuvio_setup);
        else if (nuvio.loading) syncStatus = activity.getString(R.string.reco_feed_loading, provider);
        else if (nuvio.failed) syncStatus = activity.getString(nuvio.librarySyncedAt > 0 ? R.string.reco_feed_cached : R.string.reco_feed_error, provider);
        else if (nuvio.librarySyncedAt > 0) syncStatus = activity.getString(R.string.reco_feed_synced, provider,
                DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(nuvio.librarySyncedAt)));
        else syncStatus = provider;
        catalogReady = nuvio.connected() && nuvio.librarySyncedAt > 0 && !nuvio.loading && !nuvio.failed;
        catalogEmpty = (showSeries ? shows : movies).isEmpty();
        if (!list.hasFocus()) updateStatus();
        adapter.replace(showSeries ? shows : movies); updateVisibility();
    }
    private void renderTv() {
        List<CatalogItem> cards = new ArrayList<>(); tvPrograms.clear();
        for (TvProgram item : tv.items(tvResume, tvChannel)) {
            String detail = item.app + (item.channel.isEmpty() ? "" : " \u00B7 " + item.channel);
            if (tvResume && item.nextType == TvProgram.NEXT) detail += " · " + activity.getString(R.string.nuvio_next_episode);
            else if (tvResume && item.nextType == TvProgram.NEW) detail += " · " + activity.getString(R.string.nuvio_new_episode);
            else if (tvResume && item.percent() >= 0) detail += " · " + item.percent() + "%";
            try {
                cards.add(new CatalogItem(new JSONObject().put("id", item.key).put("type", "tv").put("name", item.name)
                        .put("year", detail).put("poster", item.poster)));
                tvPrograms.put(item.key, item);
            } catch (Exception ignored) { }
        }
        String provider = activity.getString(R.string.reco_tv_provider);
        if (!tv.permitted()) syncStatus = activity.getString(R.string.reco_tv_permission);
        else if (tv.loading()) syncStatus = activity.getString(R.string.reco_feed_loading, provider);
        else if (tv.error != 0) syncStatus = activity.getString(tv.syncedAt > 0 ? R.string.reco_feed_cached : R.string.reco_feed_error, provider);
        else syncStatus = activity.getString(R.string.reco_tv_status, provider, cards.size());
        catalogReady = tv.syncedAt > 0 && tv.error == 0 && !tv.loading(); catalogEmpty = cards.isEmpty();
        if (!list.hasFocus()) updateStatus();
        adapter.replace(cards); updateVisibility();
    }
    private void renderNuvioContinue() {
        List<CatalogItem> cards = new ArrayList<>(); resumeItems.clear();
        for (NuvioProgress.Item item : nuvio.items(nuvioUpcoming)) {
            try {
                String detail = item.episodeLabel();
                if (item.kind == NuvioProgress.UPCOMING) detail += " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(item.release));
                else if (item.kind == NuvioProgress.NEXT || item.kind == NuvioProgress.NEW)
                    detail += " · " + activity.getString(item.kind == NuvioProgress.NEW ? R.string.nuvio_new_episode : R.string.nuvio_next_episode);
                else if (item.minutesLeft() > 0) detail += " · " + activity.getString(R.string.nuvio_minutes_left, item.minutesLeft());
                if (detail.startsWith(" · ")) detail = detail.substring(3);
                CatalogItem card = new CatalogItem(new JSONObject().put("id", item.id).put("type", item.type)
                        .put("name", item.name).put("poster", item.poster).put("year", detail));
                cards.add(card); resumeItems.put(item.key(), item);
            } catch (Exception ignored) { }
        }
        if (nuvio.sessionPending) syncStatus = activity.getString(R.string.reco_feed_loading, "Nuvio");
        else if (!nuvio.connected()) syncStatus = activity.getString(nuvio.expired ? R.string.nuvio_session_expired : R.string.nuvio_setup);
        else if (nuvio.loading) syncStatus = activity.getString(R.string.reco_feed_loading, "Nuvio");
        else if (nuvio.failed) syncStatus = activity.getString(nuvio.syncedAt > 0 ? R.string.reco_feed_cached : R.string.reco_feed_error, "Nuvio");
        else if (nuvio.syncedAt > 0) syncStatus = activity.getString(R.string.reco_feed_synced, "Nuvio",
                DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(nuvio.syncedAt)));
        else syncStatus = "Nuvio";
        catalogReady = nuvio.connected() && nuvio.syncedAt > 0 && !nuvio.loading && !nuvio.failed;
        catalogEmpty = cards.isEmpty();
        if (!list.hasFocus()) updateStatus(); adapter.replace(cards); updateVisibility();
    }
    private void updateStatus() {
        CharSequence message = catalogReady && catalogEmpty
                ? activity.getString(source == CatalogSource.CONTINUE ? (nuvioUpcoming ? R.string.nuvio_upcoming_empty : R.string.nuvio_resume_empty)
                    : source == TV ? R.string.reco_tv_empty
                    : source == CatalogSource.LIBRARY ? R.string.reco_watchlist_empty
                    : source == CatalogSource.NUVIO_CATALOGS ? R.string.nuvio_addons_empty : R.string.reco_empty) : syncStatus;
        if (!message.equals(status.getText())) status.setText(message);
        if (!message.equals(emptyMessage.getText())) emptyMessage.setText(message);
        emptyPanel.setVisibility(refined && catalogEmpty ? View.VISIBLE : View.GONE);
    }
    private boolean separatePage, pageVisible;
    void separatePage() {
        separatePage = true;
        if (refined) {
            ViewGroup.LayoutParams params = list.getLayoutParams();
            params.height = dp(244);
            list.setLayoutParams(params);
            list.setPadding(dp(4), dp(10), dp(12), dp(8));
            repository.posterTarget(dp(170), dp(255));
        }
        if (preview != null) preview.wallpaperContrast();
        if (refined && heroArtwork != null) {
            ((ViewGroup) heroArtwork.getParent()).removeView(heroArtwork);
            cinemaBackdrop = new CinemaBackdrop(activity, heroArtwork);
            cinemaBackdrop.setVisibility(View.GONE);
            FrameLayout root = activity.findViewById(R.id.root);
            root.addView(cinemaBackdrop, 1, new FrameLayout.LayoutParams(-1, -1));
            // The full-screen backdrop replaces the local rectangular shade.
            if (preview != null && preview.getParent() instanceof FrameLayout) {
                FrameLayout hero = (FrameLayout) preview.getParent();
                if (hero.getChildCount() > 1) hero.removeViewAt(0);
            }
        }
        updateVisibility();
    }
    void showPage(boolean shown) {
        if (!shown) pendingFocus = -1;
        pageVisible = shown;
        if (cinemaBackdrop != null) cinemaBackdrop.setVisibility(shown ? View.VISIBLE : View.GONE);
        updateVisibility();
        if (shown) refresh(AccountRefresh.Trigger.FOREGROUND, false);
    }
    void focusHeader() { if (visible()) sources[source].requestFocus(); }
    boolean visible() { return separatePage ? pageVisible : (repository.configured() || nuvioAccountSource() || source >= 2) && enabled && dockVisible && fitsAboveDock; }
    void fitAboveDock(float dockTop) {
        if (separatePage) return;
        lastDockTop = dockTop;
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) host.getLayoutParams();
        int available = Math.round(dockTop) - params.topMargin - dp(refined ? 22 : 18);
        fitsAboveDock = available >= dp(refined ? 240 : 160);
        int height = Math.max(dp(refined ? 240 : 160), Math.min(dp(refined ? 340 : 232), available));
        if (params.height != height) { params.height = height; host.setLayoutParams(params); }
        updateVisibility();
    }
    private ColorStateList buttonColors(int idle) {
        return new ColorStateList(new int[][]{new int[]{android.R.attr.state_focused}, new int[]{}}, new int[]{0xFF111111, idle});
    }
    void dockVisible(boolean visible) { dockVisible = visible; updateVisibility(); }
    private void updateVisibility() {
        host.setVisibility(visible() ? View.VISIBLE : separatePage ? View.INVISIBLE : View.GONE);
    }
    RecommendationRepository repository() { return repository; }
    NuvioResume nuvio() { return nuvio; }
    RatingService ratings() { return ratings; }
    TvCatalog tv() { return tv; }
    void openFeedback(CatalogItem item) { feedbackMenu(item); }
    void resume() { if (enabled) refresh(AccountRefresh.Trigger.FOREGROUND, false); }
    void trimMemory() { repository.trimMemory(); }
    void tick() { if (enabled) refresh(AccountRefresh.Trigger.TICK, false); }
    void pause() { if (pendingTabSwitch != null) { host.removeCallbacks(pendingTabSwitch); pendingTabSwitch = null; } host.removeCallbacks(focusRefresh); if (artworkRequest != null) host.removeCallbacks(artworkRequest); nuvio.pause(); }
    void close() { if (cinemaBackdrop != null && cinemaBackdrop.getParent() instanceof ViewGroup) ((ViewGroup) cinemaBackdrop.getParent()).removeView(cinemaBackdrop); if (pendingTabSwitch != null) { host.removeCallbacks(pendingTabSwitch); pendingTabSwitch = null; } host.removeCallbacks(focusRefresh); if (artworkRequest != null) host.removeCallbacks(artworkRequest); if (ratingRequest != null) host.removeCallbacks(ratingRequest); ratings.close(); repository.close(); tv.close(); nuvio.close(); }
    boolean focused() { return host.hasFocus(); }
    boolean returningFromItem() { return returningFromItem; }
    void returnedFromItem() { returningFromItem = false; }
    private void clearPendingRestore() {
        pendingRestorePosition = -1;
        pendingRestoreKey = "";
        pendingRestoreFocus = false;
    }
    void saveNavigation(android.os.Bundle state) {
        state.putInt("recommendation_position", lastFocusedCard);
        state.putString("recommendation_key", lastFocusedKey);
        state.putBoolean("recommendation_return", returningFromItem);
    }
    void restoreNavigation(android.os.Bundle state) {
        int savedPosition = Math.max(0, state.getInt("recommendation_position", 0));
        lastFocusedKey = state.getString("recommendation_key", "");
        returningFromItem = state.getBoolean("recommendation_return", false);
        if (adapter.values.isEmpty()) {
            lastFocusedCard = savedPosition;
            pendingRestorePosition = savedPosition;
            pendingRestoreKey = lastFocusedKey;
            pendingRestoreFocus = returningFromItem;
        } else {
            lastFocusedCard = Math.max(0, RecommendationFocus.position(adapter.values, lastFocusedKey, savedPosition));
            clearPendingRestore();
        }
    }
    boolean focusPreviousCard() {
        if (adapter.getItemCount() == 0 && pendingRestorePosition >= 0) pendingRestoreFocus = true;
        return focusCard(lastFocusedCard);
    }
    boolean focusCard(int preferred) {
        if (!visible()) return false;
        if (adapter.getItemCount() == 0) {
            if (refined && accountTab.isShown()) accountTab.requestFocus(); else sources[source].requestFocus();
            return true;
        }
        int pos = Math.max(0, Math.min(preferred, adapter.getItemCount() - 1)); pendingFocus = pos;
        RecyclerView.ViewHolder holder = list.findViewHolderForAdapterPosition(pos);
        if (holder != null) focusPending();
        else {
            ((LinearLayoutManager) list.getLayoutManager()).scrollToPositionWithOffset(pos, dp(4));
            list.post(this::focusPending);
        }
        return true;
    }
    private void focusPending() {
        if (!visible() || pendingFocus < 0) return;
        if (list.hasPendingAdapterUpdates() || list.isLayoutRequested()) {
            list.postOnAnimation(this::focusPending);
            return;
        }
        RecyclerView.ViewHolder holder = list.findViewHolderForAdapterPosition(pendingFocus);
        if (holder != null && holder.itemView.requestFocus()) pendingFocus = -1;
    }
    void menu() {
        String choiceStatus = repository.feedbackSyncEnabled() || repository.feedbackSyncMessage() == R.string.reco_sync_connection_changed
                ? activity.getString(repository.feedbackSyncMessage()) : "";
        if (refined) {
            List<String> options = new ArrayList<>();
            options.add(activity.getString(R.string.reco_refresh));
            options.add(activity.getString(enabled ? R.string.reco_hide : R.string.reco_show));
            options.add(activity.getString(R.string.reco_reset_feedback));
            options.add(activity.getString(nuvio.connected() ? R.string.nuvio_disconnect : R.string.nuvio_connect));
            if (repository.enhanced() && source == CatalogSource.RECENT) options.add(activity.getString(repository.recentOnly() ? R.string.reco_all_years : R.string.reco_recent_years));
            final int ratingChoice = options.size();
            options.add(activity.getString(R.string.ratings_settings));
            final int syncChoice = options.size();
            options.add(activity.getString(repository.feedbackSyncEnabled() ? R.string.reco_sync_disable : R.string.reco_sync_enable));
            CinemaMenu.show(activity, activity.getString(R.string.reco_menu),
                    choiceStatus.isEmpty() ? syncStatus : syncStatus + "\n" + choiceStatus, options, choice -> {
                if (choice == ratingChoice) { ratingSettings(); }
                else if (choice == syncChoice) { feedbackSyncMenu(); }
                else if (choice == 0) refresh(AccountRefresh.Trigger.FORCE, true);
                else if (choice == 1) {
                    enabled = !enabled; activity.getSharedPreferences("recommendations", 0).edit().putBoolean("enabled", enabled).apply();
                    updateVisibility(); if (enabled) refresh(AccountRefresh.Trigger.FOREGROUND, true); focusDock.run();
                } else if (choice == 2) {
                    if (!repository.resetFeedback()) Toast.makeText(activity, R.string.reco_feedback_error, Toast.LENGTH_SHORT).show();
                    render();
                } else if (choice == 4) {
                    repository.togglePeriod(); render();
                } else {
                    enabled = true; activity.getSharedPreferences("recommendations", 0).edit().putBoolean("enabled", true).apply();
                    source(CatalogSource.CONTINUE, false); dockVisible(true); nuvio.connect();
                }
            });
            return;
        }
        int[] order = CatalogSource.displayOrder();
        List<String> labels = new ArrayList<>();
        for (int selected : order) labels.add(activity.getString(sourceNames[selected]));
        labels.add(movieTab.getText().toString()); labels.add(showTab.getText().toString());
        labels.add(refreshTab.getText().toString()); labels.add(activity.getString(enabled ? R.string.reco_hide : R.string.reco_show));
        labels.add(activity.getString(R.string.reco_reset_feedback));
        labels.add(activity.getString(nuvio.connected() ? R.string.nuvio_disconnect : R.string.nuvio_connect));
        if (repository.enhanced() && source == CatalogSource.RECENT) labels.add(activity.getString(repository.recentOnly() ? R.string.reco_all_years : R.string.reco_recent_years));
        final int ratingChoice = labels.size();
        labels.add(activity.getString(R.string.ratings_settings));
        final int syncChoice = labels.size();
        labels.add(activity.getString(repository.feedbackSyncEnabled() ? R.string.reco_sync_disable : R.string.reco_sync_enable));
        new AlertDialog.Builder(activity, dialogTheme).setTitle(activity.getString(R.string.reco_menu)
                + (choiceStatus.isEmpty() ? "" : "\n" + choiceStatus))
                .setItems(labels.toArray(new String[0]), (dialog, choice) -> {
                    if (choice == ratingChoice) { ratingSettings(); }
                    else if (choice == syncChoice) { feedbackSyncMenu(); }
                    else if (choice == order.length + 6) {
                        repository.togglePeriod(); render();
                    }
                    else if (choice == order.length + 5) {
                        enabled = true; activity.getSharedPreferences("recommendations", 0).edit().putBoolean("enabled", true).apply();
                        source(CatalogSource.CONTINUE, false); dockVisible(true); nuvio.connect();
                    }
                    else if (choice == order.length + 4) {
                        if (!repository.resetFeedback()) Toast.makeText(activity, R.string.reco_feedback_error, Toast.LENGTH_SHORT).show();
                        render();
                    }
                    else if (choice == order.length + 2) refresh(AccountRefresh.Trigger.FORCE, true);
                    else if (choice == order.length + 3) {
                        enabled = !enabled; activity.getSharedPreferences("recommendations", 0).edit().putBoolean("enabled", enabled).apply();
                        updateVisibility(); if (enabled) refresh(AccountRefresh.Trigger.FOREGROUND, true); focusDock.run();
                    } else {
                        enabled = true; activity.getSharedPreferences("recommendations", 0).edit().putBoolean("enabled", true).apply();
                        if (choice < order.length) source(order[choice], true);
                        else if (source == TV && choice == order.length) { channelMenu(); return; }
                        else category(choice == order.length + 1);
                        dockVisible(true); focusDock.run(); focusCard(0);
                    }
                }).setPositiveButton(R.string.done, null).show();
    }
    private EditText ratingKeyInput(int hint, int maxLength) {
        EditText input = new EditText(activity);
        input.setSingleLine(true); input.setHint(hint);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(maxLength)});
        return input;
    }
    private void ratingSettings() {
        LinearLayout fields = new LinearLayout(activity); fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), 0, dp(20), 0);
        EditText mdbInput = ratingKeyInput(R.string.ratings_mdb_hint, 128);
        EditText tmdbInput = ratingKeyInput(R.string.ratings_tmdb_hint, 4096);
        fields.addView(mdbInput); fields.addView(tmdbInput);
        AlertDialog.Builder dialog = new AlertDialog.Builder(activity, dialogTheme)
                .setTitle(R.string.ratings_settings).setMessage(R.string.ratings_explain).setView(fields)
                .setPositiveButton(R.string.ratings_save, (d, w) -> {
                    if (!ratings.configure(mdbInput.getText().toString().trim(), tmdbInput.getText().toString().trim())) {
                        Toast.makeText(activity, R.string.ratings_key_error, Toast.LENGTH_LONG).show(); return;
                    }
                    Toast.makeText(activity, R.string.ratings_saved, Toast.LENGTH_LONG).show();
                    if (lastFocusedCard < adapter.values.size()) showPreview(lastFocusedCard);
                }).setNegativeButton(android.R.string.cancel, null);
        if (ratings.configured()) dialog.setNeutralButton(R.string.ratings_remove, (d, w) -> {
            ratings.clear();
            if (lastFocusedCard < adapter.values.size()) showPreview(lastFocusedCard);
        });
        dialog.show();
    }
    private void feedbackMenu(CatalogItem item) {
        int[] names = {R.string.reco_more_like_this, R.string.reco_not_interested,
                "series".equals(item.type) ? (repository.feedbackSyncEnabled() ? R.string.reco_finished_series_sync : R.string.reco_finished_series)
                        : (repository.feedbackSyncEnabled() ? R.string.reco_seen_sync : R.string.reco_seen),
                "series".equals(item.type) ? (repository.feedbackSyncEnabled() ? R.string.reco_finished_liked_sync : R.string.reco_finished_liked)
                        : (repository.feedbackSyncEnabled() ? R.string.reco_seen_liked_sync : R.string.reco_seen_liked), R.string.reco_clear_choice};
        String[] labels = new String[names.length]; for (int i = 0; i < names.length; i++) labels[i] = activity.getString(names[i]);
        Runnable[] afterDismiss = new Runnable[1];
        AlertDialog feedbackDialog = new AlertDialog.Builder(activity, dialogTheme).setTitle(item.name)
                .setItems(labels, (dialog, choice) -> {
                    if (choice == 0 && RecommendationTaste.tags(item.genres).isEmpty()
                            && (!repository.enhanced() || (item.allGenres.isEmpty() && item.cast.isEmpty() && item.directors.isEmpty()))) {
                        Toast.makeText(activity, R.string.reco_not_enough_info, Toast.LENGTH_LONG).show(); return;
                    }
                    String[] decisions = {RecommendationTaste.MORE, RecommendationTaste.HIDE,
                            "series".equals(item.type) ? RecommendationTaste.COMPLETED : RecommendationTaste.SEEN, RecommendationTaste.SEEN_LIKED, ""};
                    String nextKey = RecommendationFocus.after(adapter.values, RecommendationFocus.key(item));
                    int nextPosition = lastFocusedCard;
                    int feedbackSource = source; boolean feedbackSecondary = secondary();
                    if (!repository.choose(item, decisions[choice])) {
                        Toast.makeText(activity, R.string.reco_feedback_error, Toast.LENGTH_SHORT).show(); return;
                    }
                    pendingFocus = -1;
                    render();
                    // Restore after the dialog releases window focus, using the next title from
                    // the original list, even when the evaluation has reordered the new list.
                    afterDismiss[0] = () -> {
                        if (visible() && source == feedbackSource && secondary() == feedbackSecondary)
                            focusCard(RecommendationFocus.position(adapter.values, nextKey, nextPosition));
                    };
                }).setNegativeButton(R.string.done, null).create();
        feedbackDialog.setOnDismissListener(dialog -> {
            if (afterDismiss[0] != null) list.postOnAnimation(afterDismiss[0]);
        });
        feedbackDialog.show();
    }
    private void feedbackSyncMenu() {
        if (repository.feedbackSyncEnabled()) { repository.toggleFeedbackSync(); return; }
        new AlertDialog.Builder(activity, dialogTheme).setTitle(R.string.reco_sync_enable)
                .setMessage(R.string.reco_sync_explain)
                .setPositiveButton(R.string.reco_sync_enable, (dialog, which) -> repository.toggleFeedbackSync())
                .setNegativeButton(android.R.string.cancel, null).show();
    }
    private void open(CatalogItem title) {
        if (source == CatalogSource.CONTINUE) {
            NuvioProgress.Item item = resumeItems.get(title.type + ":" + title.id);
            if (item == null) return;
            if (item.kind == NuvioProgress.UPCOMING) { Toast.makeText(activity, R.string.nuvio_not_released, Toast.LENGTH_SHORT).show(); return; }
            try { activity.startActivity(NuvioLinks.resumeIntent(activity.getPackageManager(), item)); returningFromItem = true; }
            catch (Exception ignored) { Toast.makeText(activity, R.string.reco_open_error, Toast.LENGTH_LONG).show(); }
            return;
        }
        if ("tv".equals(title.type)) {
            try { activity.startActivity(TvCatalog.intent(tvPrograms.get(title.id))); returningFromItem = true; }
            catch (Exception ignored) { Toast.makeText(activity, R.string.reco_open_error, Toast.LENGTH_LONG).show(); }
            return;
        }
        try { activity.startActivity(NuvioLinks.detailIntent(activity.getPackageManager(), title.type, title.id)); returningFromItem = true; }
        catch (Exception ignored) { Toast.makeText(activity, R.string.reco_open_error, Toast.LENGTH_LONG).show(); }
    }
    private final class Posters extends RecyclerView.Adapter<Poster> {
        private final List<CatalogItem> values = new ArrayList<>();
        private int renderedSource = -1;
        private String resumeSignature = "";
        private boolean renderedSecondary;
        Posters() { setHasStableIds(true); }
        void replace(List<CatalogItem> next) {
            List<CatalogItem> limited = next.subList(0, Math.min(100, next.size()));
            StringBuilder signature = new StringBuilder();
            if (source == CatalogSource.CONTINUE) for (NuvioProgress.Item item : nuvio.items(nuvioUpcoming))
                signature.append(item.key()).append('/').append(item.video).append('/').append(item.position).append('/').append(item.duration).append(';');
            boolean same = renderedSource == source && renderedSecondary == secondary()
                    && values.size() == limited.size() && resumeSignature.equals(signature.toString());
            if (same) for (int i = 0; i < values.size(); i++) {
                CatalogItem a = values.get(i), b = limited.get(i);
                if (!a.id.equals(b.id) || !a.type.equals(b.type) || !a.name.equals(b.name)
                        || !a.year.equals(b.year) || !a.poster.equals(b.poster)
                        || !a.description.equals(b.description)
                        || !a.rating.equals(b.rating) || !a.genres.equals(b.genres)
                        || !a.provider.equals(b.provider)) { same = false; break; }
            }
            if (same) return;
            boolean contextChanged = renderedSource != source || renderedSecondary != secondary();
            boolean resumeChanged = !resumeSignature.equals(signature.toString());
            List<CatalogItem> replacement = new ArrayList<>(limited);
            boolean applyPendingRestore = !contextChanged && !replacement.isEmpty() && pendingRestorePosition >= 0;
            String focusedKey = applyPendingRestore ? pendingRestoreKey : (contextChanged ? "" : lastFocusedKey);
            int fallbackPosition = applyPendingRestore ? pendingRestorePosition : lastFocusedCard;
            boolean restoreFocus = !contextChanged && list.hasFocus();
            boolean restoreHydratedFocus = applyPendingRestore && pendingRestoreFocus;
            if (applyPendingRestore) clearPendingRestore();
            resumeSignature = signature.toString();
            renderedSource = source; renderedSecondary = secondary();
            // Keep in-flight images on ordinary refreshes. A different catalog cancels obsolete work.
            if (contextChanged) {
                repository.beginPosterBatch();
                if (artworkRequest != null) host.removeCallbacks(artworkRequest);
                if (heroArtwork != null) { heroArtwork.animate().cancel(); heroArtwork.setTag(null); heroArtwork.setImageDrawable(null); }
                values.clear(); values.addAll(replacement);
                if (!values.isEmpty() || pendingRestorePosition < 0) {
                    lastFocusedCard = Math.max(0, RecommendationFocus.position(values, focusedKey, fallbackPosition));
                }
                selectedPreviewPos = -1;
                notifyDataSetChanged();
            } else {
                List<CatalogItem> previous = new ArrayList<>(values);
                androidx.recyclerview.widget.DiffUtil.DiffResult diff = androidx.recyclerview.widget.DiffUtil.calculateDiff(
                        new androidx.recyclerview.widget.DiffUtil.Callback() {
                            @Override public int getOldListSize() { return previous.size(); }
                            @Override public int getNewListSize() { return replacement.size(); }
                            @Override public boolean areItemsTheSame(int oldPosition, int newPosition) {
                                CatalogItem a = previous.get(oldPosition), b = replacement.get(newPosition);
                                return a.id.equals(b.id) && a.type.equals(b.type);
                            }
                            @Override public boolean areContentsTheSame(int oldPosition, int newPosition) {
                                CatalogItem a = previous.get(oldPosition), b = replacement.get(newPosition);
                                return !resumeChanged && a.name.equals(b.name)
                                        && a.year.equals(b.year) && a.poster.equals(b.poster)
                                        && a.description.equals(b.description) && a.rating.equals(b.rating)
                                        && a.genres.equals(b.genres) && a.provider.equals(b.provider);
                            }
                        });
                values.clear(); values.addAll(replacement);
                if (!values.isEmpty() || pendingRestorePosition < 0) {
                    lastFocusedCard = Math.max(0, RecommendationFocus.position(values, focusedKey, fallbackPosition));
                }
                diff.dispatchUpdatesTo(this);
            }
            final int restoredPosition = lastFocusedCard;
            if (restoreFocus || restoreHydratedFocus) list.postOnAnimation(() -> {
                if (visible() && (restoreHydratedFocus || list.hasFocus())) focusCard(restoredPosition);
            });
            if (preview != null) {
                if (values.isEmpty()) {
                    preview.clear();
                    if (artworkRequest != null) host.removeCallbacks(artworkRequest);
                    if (heroArtwork != null) { heroArtwork.setTag(null); heroArtwork.setImageDrawable(null); }
                }
                else showPreview(Math.min(lastFocusedCard, values.size() - 1));
            }
        }
        @Override public long getItemId(int position) { return (values.get(position).type + values.get(position).id).hashCode(); }
        @Override public int getItemCount() { return values.size(); }
        @NonNull @Override public Poster onCreateViewHolder(@NonNull ViewGroup parent, int viewType) { return new Poster(); }
        @Override public void onBindViewHolder(@NonNull Poster holder, int position) {
            CatalogItem title = values.get(position);
            String boundKey = title.type + ":" + title.id;
            if (!boundKey.equals(holder.boundKey)) {
                holder.itemView.animate().cancel();
                holder.itemView.setScaleX(1f); holder.itemView.setScaleY(1f);
                holder.itemView.setTranslationY(0f);
                holder.itemView.setTranslationZ(0f);
                holder.boundKey = boundKey;
            }
            if (holder.title != null) holder.title.setText(title.name);
            if (holder.year != null) holder.year.setText(caption(title));
            if (refined) holder.itemView.setSelected(position == lastFocusedCard);
            NuvioProgress.Item resume = source == CatalogSource.CONTINUE ? resumeItems.get(title.type + ":" + title.id) : null;
            holder.progress.setVisibility(resume != null && resume.percent() >= 0 ? View.VISIBLE : View.GONE);
            if (resume != null) holder.progress.setProgress(Math.max(0, resume.percent()));
            ViewGroup.LayoutParams params = holder.itemView.getLayoutParams();
            int width = dp("tv".equals(title.type) ? 168 : refined ? (separatePage ? 156 : 128) : source == CatalogSource.CONTINUE ? 156 : 120);
            if (params.width != width) { params.width = width; holder.itemView.setLayoutParams(params); }
            holder.itemView.setContentDescription(title.name + " \u00B7 " + caption(title));
            if (source == CatalogSource.TV && "tv".equals(title.type)) {
                repository.localPoster(title.poster, holder.image);
            } else {
                repository.poster(title.poster, holder.image);
            }
        }
    }
    private final class Poster extends RecyclerView.ViewHolder {
        String boundKey = "";
        final ImageView image;
        final TextView title, year;
        final ProgressBar progress;
        Poster() {
            super(new LinearLayout(activity)); LinearLayout card = (LinearLayout) itemView;
            card.setId(R.id.recommendation_card); card.setOrientation(LinearLayout.VERTICAL);
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(dp(100), -1); params.rightMargin = dp(refined ? 14 : 15);
            card.setLayoutParams(params); card.setPadding(refined ? 0 : dp(3), refined ? 0 : dp(3), refined ? 0 : dp(3), refined ? 0 : dp(3));
            card.setFocusable(true); card.setClickable(true);
            image = new ImageView(activity); image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackgroundColor(0xFF151A22); card.addView(image, new LinearLayout.LayoutParams(-1, 0, 1));
            if (refined) {
                final float cornerRadius = dp(10);
                card.setOutlineProvider(new android.view.ViewOutlineProvider() {
                    @Override public void getOutline(View view, android.graphics.Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cornerRadius);
                    }
                });
                card.setClipToOutline(true);
                card.setBackgroundColor(0xFF151A22);
                StateListDrawable selection = new StateListDrawable();
                selection.addState(new int[]{android.R.attr.state_focused},
                        HomeAppearance.surface(cornerRadius, 0, Math.max(2, dp(2.5f)), 0xFFFFFFFF));
                selection.addState(new int[]{android.R.attr.state_selected},
                        HomeAppearance.surface(cornerRadius, 0, Math.max(1, dp(1.5f)), 0x80F0C674));
                selection.addState(new int[]{},
                        HomeAppearance.surface(cornerRadius, 0, Math.max(1, dp(1f)), 0x1AFFFFFF));
                card.setForeground(selection);
            } else {
                StateListDrawable selection = new StateListDrawable();
                GradientDrawable focusedBg = new GradientDrawable(); focusedBg.setCornerRadius(dp(7));
                focusedBg.setColor(0xFF202C43); focusedBg.setStroke(dp(2), 0xFFB1C6FF);
                GradientDrawable idleBg = new GradientDrawable(); idleBg.setCornerRadius(dp(7));
                idleBg.setColor(0x00141416);
                selection.addState(new int[]{android.R.attr.state_focused}, focusedBg);
                selection.addState(new int[]{}, idleBg);
                card.setBackground(selection);
            }
            progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal); progress.setMax(100);
            progress.setProgressTintList(ColorStateList.valueOf(0xFF9CB7FF)); progress.setVisibility(View.GONE);
            card.addView(progress, new LinearLayout.LayoutParams(-1, dp(4)));
            if (refined) {
                title = null;
                year = null;
            } else {
                title = text("", 11, Color.WHITE); title.setMaxLines(1); title.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(title, new LinearLayout.LayoutParams(-1, dp(20)));
                year = text("", 10, 0xFF9BA3B3); year.setMaxLines(1); year.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(year, new LinearLayout.LayoutParams(-1, dp(16)));
            }
            card.setOnClickListener(v -> {
                int pos = getBindingAdapterPosition();
                if (pos >= 0 && pos < adapter.values.size()) open(adapter.values.get(pos));
            });
            card.setOnLongClickListener(v -> {
                int pos = getBindingAdapterPosition();
                if (pos < 0 || pos >= adapter.values.size()) return false;
                CatalogItem item = adapter.values.get(pos);
                if ("tv".equals(item.type) || source == CatalogSource.CONTINUE) return false;
                feedbackMenu(item);
                return true;
            });
            card.setOnKeyListener((v, key, event) -> {
                if (ContextMenuKeys.isContextMenuKey(key)) {
                    int pos = getBindingAdapterPosition();
                    if (pos < 0 || pos >= adapter.values.size()) return false;
                    CatalogItem item = adapter.values.get(pos);
                    if ("tv".equals(item.type) || source == CatalogSource.CONTINUE) return false;
                    if (ContextMenuKeys.isTrigger(event)) feedbackMenu(item);
                    return true;
                }
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (key == KeyEvent.KEYCODE_DPAD_DOWN) { focusDock.run(); return true; }
                if (key == KeyEvent.KEYCODE_DPAD_UP) { (refined ? sources[source] : (secondary() ? showTab : movieTab)).requestFocus(); return true; }
                int current = getBindingAdapterPosition();
                if (current == RecyclerView.NO_POSITION) return false;
                if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    int from = pendingFocus >= 0 ? pendingFocus : current;
                    focusCard(from + (key == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1));
                    return true;
                }
                return false;
            });
            card.setOnFocusChangeListener((v, focused) -> {
                v.animate().cancel();
                float scale = focused && animations ? 1.06f : 1f;
                if (animations) v.animate().scaleX(scale).scaleY(scale)
                        .translationY(focused && !reducedMotion ? -dp(4) : 0f)
                        .translationZ(focused ? dp(8) : 0f)
                        .setDuration(reducedMotion ? Motion.REDUCED_MS : Motion.FOCUS_MS)
                        .setInterpolator(FOCUS_INTERPOLATOR).start();
                else { v.setScaleX(1f); v.setScaleY(1f); v.setTranslationY(0f); v.setTranslationZ(0f); }
                if (focused) {
                    int position = getBindingAdapterPosition();
                    if (position >= 0 && position < adapter.values.size()) {
                        CatalogItem selected = adapter.values.get(position);
                        lastFocusedCard = position;
                        lastFocusedKey = RecommendationFocus.key(selected);
                        if (refined) showPreview(position);
                        else status.setText(selected.name + " \u00B7 " + caption(selected));
                    }
                } else if (!refined) updateStatus();
            });
        }
    }
    private void showPreview(int position) {
        if (preview == null || position < 0 || position >= adapter.values.size()) return;
        CatalogItem item = adapter.values.get(position);
        if (selectedPreviewPos != position) {
            if (selectedPreviewPos >= 0) {
                RecyclerView.ViewHolder oldHolder = list.findViewHolderForAdapterPosition(selectedPreviewPos);
                if (oldHolder != null) oldHolder.itemView.setSelected(false);
            }
            RecyclerView.ViewHolder newHolder = list.findViewHolderForAdapterPosition(position);
            if (newHolder != null) newHolder.itemView.setSelected(true);
            selectedPreviewPos = position;
        }
        RatingData cached = ratings.cached(item.type, item.id);
        List<RatingData.Cell> formatted = cached == null ? java.util.Collections.emptyList() : cached.cells(activity.getResources().getConfiguration().getLocales().get(0), activity.getString(R.string.ratings_votes), activity.getString(R.string.ratings_reviews_short));
        preview.show(item, caption(item), formatted);
        if (heroArtwork != null) {
            if (artworkRequest != null) host.removeCallbacks(artworkRequest);
            if (item.id.matches("tt[0-9]+")) {
                String identity = RecommendationFocus.key(item);
                artworkRequest = () -> {
                    if (visible() && identity.equals(lastFocusedKey))
                        repository.artwork("https://images.metahub.space/background/medium/" + item.id + "/img",
                                heroArtwork, dp(720), dp(405), animations && !reducedMotion,
                                cinemaBackdrop != null ? 1f : 0.60f);
                };
                host.postDelayed(artworkRequest, 180);
            } else {
                heroArtwork.setTag(null);
                heroArtwork.setImageDrawable(null);
            }
        }
        if (ratingRequest != null) host.removeCallbacks(ratingRequest);
        if (cached == null && ratings.configured()) {
            String identity = RecommendationFocus.key(item);
            ratingRequest = () -> { if (!visible() || !identity.equals(lastFocusedKey) || !preview.isShown()) return; ratings.request(item.type, item.id, data -> {
                if (!visible() || !identity.equals(lastFocusedKey) || !preview.isShown()) return;
                preview.show(item, caption(item), data.cells(activity.getResources().getConfiguration().getLocales().get(0), activity.getString(R.string.ratings_votes), activity.getString(R.string.ratings_reviews_short)));
            }); };
            host.postDelayed(ratingRequest, 700);
        }
    }
    private String caption(CatalogItem item) {
        if (source == CatalogSource.NUVIO_CATALOGS) {
            return (!item.provider.isEmpty() ? item.provider : "Nuvio") + (item.year.isEmpty() ? "" : " · " + item.year);
        }
        if (source == CatalogSource.LIBRARY) {
            return "Nuvio" + (item.year.isEmpty() ? "" : " · " + item.year);
        }
        if (source == CatalogSource.TRENDING || source == CatalogSource.RECENT) {
            String origin = "TMDb".equals(item.provider) ? "TMDb" : "Cinemeta";
            return origin + (item.year.isEmpty() ? "" : " · " + item.year);
        }
        if ("TMDb".equals(item.provider)) return "TMDb · " + item.year;
        return item.year;
    }
}
