package com.gathin.tvhome;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONObject;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Single unified Neovia theme implementing Stitch "2B · Scène Libre — Bandeau d'applis en verre".
 * Deep OLED obsidian (#06080C), smoked glass pills, alabaster white focus (#F8FAFC), zero neon,
 * zero technical format badges, detailed live weather, and deterministic 4-zone D-pad navigation.
 */
final class SceneLibreView extends FrameLayout {
    private static final int BG = 0xFF06080C;
    private static final int GLASS_FILL = 0xC40A0E16;
    private static final int GLASS_STROKE = 0x26FFFFFF;
    private static final int ALABASTER = 0xFFF8FAFC;
    private static final int INK = 0xFF06080C;
    private static final int TEXT_MID = 0xFFCBD5E1;
    private static final int TEXT_DIM = 0xFF94A3B8;
    private static final Interpolator DECEL = new DecelerateInterpolator(1.6f);

    static final int MODE_HOME = 0;
    static final int MODE_CONTINUE = 1;
    static final int MODE_LIBRARY = 2;
    static final int MODE_CATALOGS = 3;
    static final int MODE_DISCOVER = 4;
    static final int MODE_TRENDING = 5;
    static final int MODE_CHANNELS = 6;
    static final int MODE_APPS = 7;

    private final Activity activity;
    private final Typeface font;
    private final RecommendationRepository repository;
    private final NuvioResume nuvio;
    private final RatingService ratings;
    private final TvCatalog tv;
    private final AppAdapter appAdapter;
    private final Runnable openMenu;
    private final Consumer<CatalogItem> openFeedback;
    private final boolean animations, reducedMotion;

    // Background & scrim
    private final ImageView stageArtwork;
    private final View browseDimOverlay;

    // Top telemetry corners
    private final TextView moviesPill, seriesPill;
    private final TextView weatherView, clockView, dateView;
    private final View menuButton;

    // Home stage (2B)
    private final FrameLayout homeStage;
    private final TextView homeBadge, homeMeta, homeTitle, homeSynopsis;
    private final LinearLayout homeRatingsRow;
    private final TextView homePlayBtn, homeOptionsBtn;
    private final LinearLayout resumePeek;
    private final ImageView resumePeekPoster;
    private final TextView resumePeekBadge, resumePeekTitle, resumePeekSub;
    private final ProgressBar resumePeekProgress;

    // Browse stage (2B-1, 2B-2, 2B-4, Reprendre, Découvrir, Tendances, Mes applis)
    private final LinearLayout browseStage;
    private final TextView browseHeading, browseCount, browsePreviewTitle, browsePreviewMeta, browsePreviewSynopsis;
    private final LinearLayout browseRatingsRow;
    private final RecyclerView browseList;
    private final BrowseAdapter browseAdapter;
    private final LinearLayout emptyBox;
    private final TextView emptyText, emptyActionBtn;

    // Bottom floating app strip + command dock
    private final LinearLayout appStrip;
    private final List<View> appStripButtons = new ArrayList<>();
    private final LinearLayout dockCapsule;
    private final TextView[] dockButtons = new TextView[4];
    private final int[] dockModes = {
            MODE_HOME, MODE_CONTINUE, MODE_TRENDING, MODE_CHANNELS
    };

    private int mode = MODE_HOME;
    private boolean showSeries;
    private String lastArtKey = "";
    private CatalogItem featuredItem;
    private int featuredSource = CatalogSource.TRENDING;
    private NuvioProgress.Item peekItem;
    private final Map<String, NuvioProgress.Item> resumeMap = new HashMap<>();
    private final Map<String, TvProgram> tvMap = new HashMap<>();
    private String lastBrowseSig = "";
    private int lastBrowsePos;
    private Runnable artworkTask, ratingTask, retryChannelTask;
    private final android.os.Handler retryHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean closed;

    SceneLibreView(Activity activity,
                   RecommendationRepository repository,
                   NuvioResume nuvio,
                   RatingService ratings,
                   TvCatalog tv,
                   AppAdapter appAdapter,
                   Runnable openMenu,
                   Consumer<CatalogItem> openFeedback,
                   boolean animations,
                   boolean reducedMotion) {
        super(activity);
        this.activity = activity;
        this.repository = repository;
        this.nuvio = nuvio;
        this.ratings = ratings;
        this.tv = tv;
        this.appAdapter = appAdapter;
        this.openMenu = openMenu;
        this.openFeedback = openFeedback;
        this.animations = animations;
        this.reducedMotion = reducedMotion;

        font = activity.getResources().getFont(R.font.outfit);
        showSeries = activity.getSharedPreferences("recommendations", 0).getBoolean("series", false);
        repository.posterTarget(dp(170), dp(255));
        setBackgroundColor(BG);
        setFocusable(false);
        setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);

        // 1. Full-bleed OLED backdrop + single pre-baked cinema scrim
        stageArtwork = new ImageView(activity);
        stageArtwork.setScaleType(ImageView.ScaleType.CENTER_CROP);
        stageArtwork.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(stageArtwork, new LayoutParams(-1, -1));

        addView(new ScrimView(activity), new LayoutParams(-1, -1));

        browseDimOverlay = new View(activity);
        browseDimOverlay.setBackgroundColor(0xC806080C);
        browseDimOverlay.setVisibility(GONE);
        browseDimOverlay.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(browseDimOverlay, new LayoutParams(-1, -1));

        // 2. Main safe-margin container (exact 2B proportions)
        LinearLayout shell = new LinearLayout(activity);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setPadding(dp(40), dp(24), dp(40), dp(18));
        shell.setClipChildren(false);
        shell.setClipToPadding(false);
        shell.setFocusable(false);
        addView(shell, new LayoutParams(-1, -1));

        // ---- TOP FLOATING TELEMETRY CORNERS ----
        LinearLayout topRow = new LinearLayout(activity);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.setFocusable(false);

        // Brand pill
        TextView brand = text("NEOVIA", 14, ALABASTER);
        brand.setFontVariationSettings("'wght' 700");
        brand.setLetterSpacing(0.10f);
        brand.setPadding(dp(16), dp(9), dp(16), dp(9));
        brand.setBackground(glass(dp(20)));
        topRow.addView(brand, new LinearLayout.LayoutParams(-2, -2));

        // Media toggle pill (Films | Séries)
        LinearLayout toggleTrack = new LinearLayout(activity);
        toggleTrack.setOrientation(LinearLayout.HORIZONTAL);
        toggleTrack.setPadding(dp(4), dp(4), dp(4), dp(4));
        toggleTrack.setBackground(glass(dp(20)));
        LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(-2, -2);
        toggleLp.setMarginStart(dp(12));
        moviesPill = makeTopToggle(R.string.reco_movies, false);
        seriesPill = makeTopToggle(R.string.reco_shows, true);
        toggleTrack.addView(moviesPill);
        toggleTrack.addView(seriesPill);
        topRow.addView(toggleTrack, toggleLp);

        topRow.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1));

        // Top-right detailed weather + clock pill
        LinearLayout telemetry = new LinearLayout(activity);
        telemetry.setOrientation(LinearLayout.HORIZONTAL);
        telemetry.setGravity(Gravity.CENTER_VERTICAL);
        telemetry.setPadding(dp(16), dp(7), dp(16), dp(7));
        telemetry.setBackground(glass(dp(20)));

        weatherView = text("", 11, TEXT_MID);
        weatherView.setMaxLines(3);
        weatherView.setLineSpacing(dp(1.5f), 1f);
        weatherView.setFocusable(false);
        telemetry.addView(weatherView, new LinearLayout.LayoutParams(-2, -2));

        View divider = new View(activity);
        divider.setBackgroundColor(0x28FFFFFF);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(dp(1), dp(28));
        divLp.setMargins(dp(14), 0, dp(14), 0);
        telemetry.addView(divider, divLp);

        LinearLayout timeCol = new LinearLayout(activity);
        timeCol.setOrientation(LinearLayout.VERTICAL);
        timeCol.setGravity(Gravity.END);
        clockView = text("", 18, ALABASTER);
        clockView.setFontVariationSettings("'wght' 600");
        clockView.setLetterSpacing(-0.01f);
        dateView = text("", 11, TEXT_DIM);
        timeCol.addView(clockView, new LinearLayout.LayoutParams(-2, -2));
        timeCol.addView(dateView, new LinearLayout.LayoutParams(-2, -2));
        telemetry.addView(timeCol, new LinearLayout.LayoutParams(-2, -2));

        topRow.addView(telemetry, new LinearLayout.LayoutParams(-2, -2));

        // Compact circular menu button
        TextView menuBtn = text("⋯", 18, ALABASTER);
        menuBtn.setGravity(Gravity.CENTER);
        menuBtn.setFocusable(true);
        menuBtn.setClickable(true);
        menuBtn.setContentDescription(activity.getString(R.string.reco_menu));
        menuBtn.setBackground(circleFocusBackground());
        menuBtn.setOnClickListener(v -> openMenu.run());
        menuBtn.setOnFocusChangeListener((v, f) -> menuBtn.setTextColor(f ? INK : ALABASTER));
        menuBtn.setOnKeyListener((v, key, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) { seriesPill.requestFocus(); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) { focusStage(); return true; }
            return key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_RIGHT;
        });
        LinearLayout.LayoutParams menuLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        menuLp.setMarginStart(dp(10));
        topRow.addView(menuBtn, menuLp);
        menuButton = menuBtn;

        shell.addView(topRow, new LinearLayout.LayoutParams(-1, -2));

        // ---- MIDDLE DYNAMIC STAGE ----
        FrameLayout center = new FrameLayout(activity);
        center.setClipChildren(true);
        center.setClipToPadding(true);
        center.setFocusable(false);
        LinearLayout.LayoutParams centerLp = new LinearLayout.LayoutParams(-1, 0, 1);
        centerLp.topMargin = dp(12);
        centerLp.bottomMargin = dp(10);
        shell.addView(center, centerLp);

        // 2B HOME STAGE
        homeStage = new FrameLayout(activity);
        homeStage.setClipChildren(false);
        homeStage.setFocusable(false);

        LinearLayout heroBlock = new LinearLayout(activity);
        heroBlock.setOrientation(LinearLayout.VERTICAL);
        heroBlock.setFocusable(false);

        LinearLayout metaLine = new LinearLayout(activity);
        metaLine.setOrientation(LinearLayout.HORIZONTAL);
        metaLine.setGravity(Gravity.CENTER_VERTICAL);

        homeBadge = text(activity.getString(R.string.scene_featured), 10, ALABASTER);
        homeBadge.setAllCaps(true);
        homeBadge.setLetterSpacing(0.10f);
        homeBadge.setFontVariationSettings("'wght' 600");
        homeBadge.setPadding(dp(11), dp(4), dp(11), dp(4));
        homeBadge.setBackground(pillSurface(0x1FFFFFFF, 0x33FFFFFF));
        metaLine.addView(homeBadge, new LinearLayout.LayoutParams(-2, -2));

        homeMeta = text("", 13, TEXT_MID);
        LinearLayout.LayoutParams hmLp = new LinearLayout.LayoutParams(-2, -2);
        hmLp.setMarginStart(dp(10));
        metaLine.addView(homeMeta, hmLp);
        heroBlock.addView(metaLine, new LinearLayout.LayoutParams(-2, -2));

        homeTitle = text("", 44, ALABASTER);
        homeTitle.setFontVariationSettings("'wght' 700");
        homeTitle.setLetterSpacing(-0.025f);
        homeTitle.setMaxLines(2);
        homeTitle.setEllipsize(TextUtils.TruncateAt.END);
        homeTitle.setLineSpacing(0, 0.98f);
        LinearLayout.LayoutParams htLp = new LinearLayout.LayoutParams(-1, -2);
        htLp.topMargin = dp(8);
        heroBlock.addView(homeTitle, htLp);

        homeSynopsis = text("", 14, 0xFFE2E8F0);
        homeSynopsis.setMaxLines(2);
        homeSynopsis.setEllipsize(TextUtils.TruncateAt.END);
        homeSynopsis.setLineSpacing(dp(2.5f), 1f);
        LinearLayout.LayoutParams hsLp = new LinearLayout.LayoutParams(-1, -2);
        hsLp.topMargin = dp(8);
        heroBlock.addView(homeSynopsis, hsLp);

        homeRatingsRow = new LinearLayout(activity);
        homeRatingsRow.setOrientation(LinearLayout.HORIZONTAL);
        homeRatingsRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hrLp = new LinearLayout.LayoutParams(-2, -2);
        hrLp.topMargin = dp(12);
        heroBlock.addView(homeRatingsRow, hrLp);

        LinearLayout ctaRow = new LinearLayout(activity);
        ctaRow.setOrientation(LinearLayout.HORIZONTAL);
        ctaRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ctaLp = new LinearLayout.LayoutParams(-2, -2);
        ctaLp.topMargin = dp(14);

        homePlayBtn = makeCtaButton("▶  " + activity.getString(R.string.scene_play), true);
        homePlayBtn.setOnClickListener(v -> {
            if (featuredItem != null) openItem(featuredItem, featuredSource);
            else switchMode(MODE_DISCOVER, true);
        });
        ctaRow.addView(homePlayBtn, new LinearLayout.LayoutParams(-2, dp(40)));

        homeOptionsBtn = makeCtaButton(activity.getString(R.string.scene_options), false);
        homeOptionsBtn.setOnClickListener(v -> {
            if (featuredItem != null && featuredSource != CatalogSource.CONTINUE) openFeedback.accept(featuredItem);
            else openMenu.run();
        });
        LinearLayout.LayoutParams optLp = new LinearLayout.LayoutParams(-2, dp(40));
        optLp.setMarginStart(dp(10));
        ctaRow.addView(homeOptionsBtn, optLp);
        heroBlock.addView(ctaRow, ctaLp);

        LayoutParams heroLp = new LayoutParams(dp(540), -2, Gravity.START | Gravity.BOTTOM);
        heroLp.bottomMargin = dp(8);
        homeStage.addView(heroBlock, heroLp);

        // Lower-right ambient Reprendre peek card
        resumePeek = new LinearLayout(activity);
        resumePeek.setOrientation(LinearLayout.HORIZONTAL);
        resumePeek.setGravity(Gravity.CENTER_VERTICAL);
        resumePeek.setPadding(dp(10), dp(10), dp(14), dp(10));
        resumePeek.setFocusable(true);
        resumePeek.setClickable(true);
        resumePeek.setBackground(peekBackground());
        resumePeek.setVisibility(GONE);

        resumePeekPoster = new ImageView(activity);
        resumePeekPoster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        clipRounded(resumePeekPoster, dp(8));
        resumePeek.addView(resumePeekPoster, new LinearLayout.LayoutParams(dp(48), dp(68)));

        LinearLayout peekText = new LinearLayout(activity);
        peekText.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(0, -2, 1);
        ptLp.setMarginStart(dp(12));
        resumePeekBadge = text("", 10, TEXT_MID);
        resumePeekBadge.setAllCaps(true);
        resumePeekBadge.setLetterSpacing(0.08f);
        resumePeekTitle = text("", 15, ALABASTER);
        resumePeekTitle.setFontVariationSettings("'wght' 600");
        resumePeekTitle.setSingleLine(true);
        resumePeekTitle.setEllipsize(TextUtils.TruncateAt.END);
        resumePeekSub = text("", 11, TEXT_DIM);
        resumePeekSub.setSingleLine(true);
        resumePeekProgress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        resumePeekProgress.setMax(100);
        resumePeekProgress.setProgressTintList(ColorStateList.valueOf(ALABASTER));
        resumePeekProgress.setProgressBackgroundTintList(ColorStateList.valueOf(0x30FFFFFF));
        LinearLayout.LayoutParams pgLp = new LinearLayout.LayoutParams(-1, dp(3));
        pgLp.topMargin = dp(6);
        peekText.addView(resumePeekBadge);
        peekText.addView(resumePeekTitle);
        peekText.addView(resumePeekSub);
        peekText.addView(resumePeekProgress, pgLp);
        resumePeek.addView(peekText, ptLp);

        resumePeek.setOnClickListener(v -> {
            if (peekItem != null) {
                try { activity.startActivity(NuvioLinks.resumeIntent(activity.getPackageManager(), peekItem)); }
                catch (Exception ignored) { Toast.makeText(activity, R.string.reco_open_error, Toast.LENGTH_SHORT).show(); }
            }
        });
        resumePeek.setOnKeyListener((v, key, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) { homeOptionsBtn.requestFocus(); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) { focusAppStrip(); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_UP) { menuButton.requestFocus(); return true; }
            return key == KeyEvent.KEYCODE_DPAD_RIGHT;
        });
        homePlayBtn.setOnKeyListener((v, key, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT) { homeOptionsBtn.requestFocus(); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) { focusAppStrip(); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_UP) { (showSeries ? seriesPill : moviesPill).requestFocus(); return true; }
            return key == KeyEvent.KEYCODE_DPAD_LEFT;
        });
        homeOptionsBtn.setOnKeyListener((v, key, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) { homePlayBtn.requestFocus(); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT && resumePeek.getVisibility() == VISIBLE) { resumePeek.requestFocus(); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) { focusAppStrip(); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_UP) { (showSeries ? seriesPill : moviesPill).requestFocus(); return true; }
            return key == KeyEvent.KEYCODE_DPAD_RIGHT;
        });
        LayoutParams peekLp = new LayoutParams(dp(290), -2, Gravity.END | Gravity.BOTTOM);
        peekLp.bottomMargin = dp(8);
        homeStage.addView(resumePeek, peekLp);
        center.addView(homeStage, new LayoutParams(-1, -1));

        // BROWSE STAGE (Reprendre, Tendances, Chaînes TV, Mes applis)
        browseStage = new LinearLayout(activity);
        browseStage.setOrientation(LinearLayout.VERTICAL);
        browseStage.setClipChildren(true);
        browseStage.setClipToPadding(false);
        browseStage.setFocusable(false);
        browseStage.setVisibility(GONE);

        LinearLayout browseInfoBox = new LinearLayout(activity);
        browseInfoBox.setOrientation(LinearLayout.VERTICAL);
        browseInfoBox.setGravity(Gravity.BOTTOM);
        browseInfoBox.setPadding(0, dp(4), 0, dp(4));
        browseInfoBox.setFocusable(false);

        LinearLayout browseHeader = new LinearLayout(activity);
        browseHeader.setOrientation(LinearLayout.HORIZONTAL);
        browseHeader.setGravity(Gravity.BOTTOM);
        browseHeading = text("", 20, ALABASTER);
        browseHeading.setFontVariationSettings("'wght' 700");
        browseHeading.setLetterSpacing(-0.02f);
        browseCount = text("", 11, TEXT_DIM);
        browseCount.setAllCaps(true);
        browseCount.setLetterSpacing(0.08f);
        LinearLayout.LayoutParams bcLp = new LinearLayout.LayoutParams(-2, -2);
        bcLp.setMarginStart(dp(12));
        bcLp.bottomMargin = dp(3);
        browseHeader.addView(browseHeading);
        browseHeader.addView(browseCount, bcLp);
        browseInfoBox.addView(browseHeader, new LinearLayout.LayoutParams(-1, -2));

        browsePreviewTitle = text("", 18, ALABASTER);
        browsePreviewTitle.setFontVariationSettings("'wght' 600");
        browsePreviewTitle.setSingleLine(true);
        browsePreviewTitle.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams bptLp = new LinearLayout.LayoutParams(dp(640), -2);
        bptLp.topMargin = dp(4);
        browseInfoBox.addView(browsePreviewTitle, bptLp);

        LinearLayout metaRatingsRow = new LinearLayout(activity);
        metaRatingsRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRatingsRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(-1, -2);
        mrLp.topMargin = dp(3);

        browsePreviewMeta = text("", 11, TEXT_MID);
        browsePreviewMeta.setSingleLine(true);
        browsePreviewMeta.setEllipsize(TextUtils.TruncateAt.END);
        metaRatingsRow.addView(browsePreviewMeta, new LinearLayout.LayoutParams(-2, -2));

        browseRatingsRow = new LinearLayout(activity);
        browseRatingsRow.setOrientation(LinearLayout.HORIZONTAL);
        browseRatingsRow.setGravity(Gravity.CENTER_VERTICAL);
        browseRatingsRow.setVisibility(GONE);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(-2, -2);
        brLp.setMarginStart(dp(12));
        metaRatingsRow.addView(browseRatingsRow, brLp);

        browseInfoBox.addView(metaRatingsRow, mrLp);

        browsePreviewSynopsis = text("", 12, 0xFFCBD5E1);
        browsePreviewSynopsis.setMaxLines(1);
        browsePreviewSynopsis.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams bpsLp = new LinearLayout.LayoutParams(dp(720), -2);
        bpsLp.topMargin = dp(4);
        browseInfoBox.addView(browsePreviewSynopsis, bpsLp);

        browseStage.addView(browseInfoBox, new LinearLayout.LayoutParams(-1, 0, 1));

        browseList = new RecyclerView(activity);
        browseList.setLayoutManager(new LinearLayoutManager(activity, RecyclerView.HORIZONTAL, false));
        browseList.setItemAnimator(null);
        browseList.setFocusable(false);
        browseList.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        browseList.setClipChildren(false);
        browseList.setClipToPadding(false);
        browseList.setPadding(dp(2), dp(6), dp(16), dp(4));
        browseAdapter = new BrowseAdapter();
        browseList.setAdapter(browseAdapter);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(-1, dp(200));
        listLp.topMargin = dp(2);
        browseStage.addView(browseList, listLp);

        emptyBox = new LinearLayout(activity);
        emptyBox.setOrientation(LinearLayout.VERTICAL);
        emptyBox.setGravity(Gravity.CENTER);
        emptyBox.setPadding(dp(28), dp(22), dp(28), dp(22));
        emptyBox.setBackground(glass(dp(18)));
        emptyText = text("", 14, TEXT_MID);
        emptyText.setGravity(Gravity.CENTER);
        emptyText.setMaxLines(3);
        emptyBox.addView(emptyText, new LinearLayout.LayoutParams(dp(460), -2));
        emptyActionBtn = makeCtaButton("", true);
        LinearLayout.LayoutParams eaLp = new LinearLayout.LayoutParams(-2, dp(38));
        eaLp.topMargin = dp(14);
        emptyActionBtn.setOnKeyListener((v, key, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) { focusAppStrip(); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_UP) { (showSeries ? seriesPill : moviesPill).requestFocus(); return true; }
            return key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT;
        });
        emptyBox.addView(emptyActionBtn, eaLp);
        emptyBox.setVisibility(GONE);
        LinearLayout.LayoutParams ebLp = new LinearLayout.LayoutParams(-2, -2);
        ebLp.gravity = Gravity.CENTER_HORIZONTAL;
        ebLp.topMargin = dp(24);
        ebLp.bottomMargin = dp(24);
        browseStage.addView(emptyBox, ebLp);

        center.addView(browseStage, new LayoutParams(-1, -1));

        // ---- BOTTOM FLOATING APP STRIP + COMMAND DOCK (exact 2B signature!) ----
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setGravity(Gravity.CENTER_HORIZONTAL);
        footer.setClipChildren(false);
        footer.setFocusable(false);

        appStrip = new LinearLayout(activity);
        appStrip.setOrientation(LinearLayout.HORIZONTAL);
        appStrip.setGravity(Gravity.CENTER);
        appStrip.setFocusable(false);
        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(-2, -2);
        stripLp.bottomMargin = dp(8);
        footer.addView(appStrip, stripLp);

        dockCapsule = new LinearLayout(activity);
        dockCapsule.setOrientation(LinearLayout.HORIZONTAL);
        dockCapsule.setGravity(Gravity.CENTER_VERTICAL);
        dockCapsule.setPadding(dp(8), dp(6), dp(8), dp(6));
        dockCapsule.setBackground(glass(dp(28)));
        dockCapsule.setElevation(dp(8));
        dockCapsule.setFocusable(false);

        int[] dockLabels = {
                R.string.scene_home, R.string.nuvio_resume, R.string.reco_trending, R.string.scene_channels
        };
        for (int i = 0; i < dockLabels.length; i++) {
            final int idx = i;
            final int targetMode = dockModes[i];
            TextView pill = text(activity.getString(dockLabels[i]), 13, TEXT_MID);
            pill.setFontVariationSettings("'wght' 550");
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(dp(16), dp(8), dp(16), dp(8));
            pill.setFocusable(true);
            pill.setClickable(true);
            pill.setBackground(dockPillBackground());
            pill.setOnClickListener(v -> switchMode(targetMode, true));
            pill.setOnFocusChangeListener((v, focused) -> paintDock());
            pill.setOnKeyListener((v, key, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (idx > 0) dockButtons[idx - 1].requestFocus();
                    return true;
                }
                if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (idx < dockButtons.length - 1) dockButtons[idx + 1].requestFocus();
                    return true;
                }
                if (key == KeyEvent.KEYCODE_DPAD_UP) { focusAppStrip(); return true; }
                return key == KeyEvent.KEYCODE_DPAD_DOWN;
            });
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(-2, dp(36));
            if (i < dockLabels.length - 1) dLp.rightMargin = dp(4);
            dockCapsule.addView(pill, dLp);
            dockButtons[i] = pill;
        }
        footer.addView(dockCapsule, new LinearLayout.LayoutParams(-2, -2));

        TextView hint = text(activity.getString(R.string.scene_nav_hint), 10, 0xFF7B8798);
        hint.setAllCaps(true);
        hint.setLetterSpacing(0.14f);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(-2, -2);
        hintLp.topMargin = dp(6);
        footer.addView(hint, hintLp);

        shell.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        // Listeners
        repository.listen(src -> post(() -> {
            if (closed) return;
            if (mode == MODE_HOME) refreshHomeHero();
            else if (src == modeToSource(mode)) refreshBrowse();
        }));
        nuvio.listen(() -> post(() -> {
            if (closed) return;
            refreshResumePeek();
            if (mode == MODE_HOME) refreshHomeHero();
            else if (mode == MODE_CONTINUE || mode == MODE_LIBRARY || mode == MODE_CATALOGS) refreshBrowse();
        }));
        tv.listen(() -> post(() -> {
            if (!closed && mode == MODE_CHANNELS) refreshBrowse();
        }));

        paintTopToggle();
        paintDock();
        updateClock();
        rebuildAppStrip();
        refreshResumePeek();
        refreshHomeHero();
    }

    TextView weatherTarget() { return weatherView; }

    void updateClock() {
        Date now = new Date();
        clockView.setText(android.text.format.DateFormat.getTimeFormat(activity).format(now));
        dateView.setText(DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault()).format(now));
    }

    void refreshApps() {
        if (closed) return;
        rebuildAppStrip();
        if (mode == MODE_APPS) refreshBrowse();
    }

    void onResume() {
        cancelChannelRetry();
        updateClock();
        refreshApps();
        refreshResumePeek();
        if (mode == MODE_HOME) refreshHomeHero();
        else refreshBrowse();
        repository.refresh(CatalogSource.RECENT, false);
        repository.refresh(CatalogSource.TRENDING, false);
        nuvio.refresh(AccountRefresh.Trigger.FOREGROUND);
        repository.refresh(CatalogSource.NUVIO_CATALOGS, false);
        tv.refresh(false);
        post(() -> {
            if (!closed && !hasFocus()) focusStage();
        });
    }

    void onPause() {
        if (artworkTask != null) removeCallbacks(artworkTask);
        if (ratingTask != null) removeCallbacks(ratingTask);
    }

    void onClose() {
        closed = true;
        cancelChannelRetry();
        onPause();
    }

    private void cancelChannelRetry() {
        if (retryChannelTask != null) {
            retryHandler.removeCallbacks(retryChannelTask);
            retryChannelTask = null;
        }
    }

    /** Back or Home always returns cleanly to the main Scène Libre stage. */
    boolean goHome() {
        if (mode != MODE_HOME) {
            switchMode(MODE_HOME, true);
            return true;
        }
        homePlayBtn.requestFocus();
        return false;
    }

    boolean handleBack() {
        if (mode != MODE_HOME) {
            switchMode(MODE_HOME, true);
            return true;
        }
        return false;
    }

    private void switchMode(int nextMode, boolean moveFocus) {
        if (mode != nextMode) {
            mode = nextMode;
            lastBrowsePos = 0;
            lastBrowseSig = "";
        }
        boolean isHome = mode == MODE_HOME;
        homeStage.setVisibility(isHome ? VISIBLE : GONE);
        browseStage.setVisibility(isHome ? GONE : VISIBLE);
        browseDimOverlay.setVisibility(isHome || mode == MODE_CHANNELS ? GONE : VISIBLE);
        paintDock();

        if (isHome) {
            refreshResumePeek();
            refreshHomeHero();
            if (moveFocus) homePlayBtn.requestFocus();
            return;
        }

        if (mode == MODE_CHANNELS) tv.refresh(false);
        else if (mode == MODE_CATALOGS || mode == MODE_DISCOVER || mode == MODE_TRENDING) {
            repository.refresh(modeToSource(mode), false);
        } else if ((mode == MODE_CONTINUE || mode == MODE_LIBRARY) && nuvio.connected()) {
            nuvio.refresh(AccountRefresh.Trigger.FOREGROUND);
        }

        refreshBrowse();
        if (moveFocus) focusStage();
    }

    private void focusStage() {
        if (mode == MODE_HOME) {
            homePlayBtn.requestFocus();
            return;
        }
        if (emptyBox.getVisibility() == VISIBLE && emptyActionBtn.getVisibility() == VISIBLE) {
            emptyActionBtn.requestFocus();
            return;
        }
        if (browseAdapter.getItemCount() > 0) {
            focusBrowseCard(lastBrowsePos);
        } else {
            focusDockActive();
        }
    }

    private void focusAppStrip() {
        if (!appStripButtons.isEmpty()) appStripButtons.get(0).requestFocus();
        else focusDockActive();
    }

    private void focusDockActive() {
        for (int i = 0; i < dockModes.length; i++) {
            if (dockModes[i] == mode) { dockButtons[i].requestFocus(); return; }
        }
        dockButtons[0].requestFocus();
    }

    private void focusBrowseCard(int pos) {
        int count = browseAdapter.getItemCount();
        if (count == 0) { focusDockActive(); return; }
        final int target = Math.max(0, Math.min(pos, count - 1));
        lastBrowsePos = target;
        RecyclerView.ViewHolder vh = browseList.findViewHolderForAdapterPosition(target);
        if (vh != null) { vh.itemView.requestFocus(); return; }
        browseList.scrollToPosition(target);
        browseList.postOnAnimation(new Runnable() {
            int tries;
            @Override public void run() {
                if (closed) return;
                RecyclerView.ViewHolder created = browseList.findViewHolderForAdapterPosition(target);
                if (created != null) created.itemView.requestFocus();
                else if (++tries < 12) browseList.postOnAnimation(this);
            }
        });
    }

    private void rebuildAppStrip() {
        appStrip.removeAllViews();
        appStripButtons.clear();
        List<AppAdapter.Entry> apps = appAdapter.displayedApps();
        int shown = Math.min(4, apps.size());
        for (int i = 0; i < shown; i++) {
            final AppAdapter.Entry entry = apps.get(i);
            View chip = makeAppChip(entry, null, i);
            appStrip.addView(chip);
            appStripButtons.add(chip);
        }
        View allBtn = makeAppChip(null, activity.getString(R.string.scene_all_apps), shown);
        appStrip.addView(allBtn);
        appStripButtons.add(allBtn);
    }

    private View makeAppChip(AppAdapter.Entry entry, String customLabel, final int index) {
        LinearLayout chip = new LinearLayout(activity);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(dp(12), dp(6), dp(14), dp(6));
        chip.setFocusable(true);
        chip.setClickable(true);
        chip.setBackground(appChipBackground());

        TextView label = text(entry != null ? entry.label : customLabel, 12, ALABASTER);
        label.setFontVariationSettings("'wght' 550");
        label.setSingleLine(true);

        if (entry != null && (entry.icon != null || entry.banner != null)) {
            ImageView icon = new ImageView(activity);
            icon.setScaleType(entry.icon != null ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
            icon.setImageDrawable(entry.icon != null ? entry.icon : entry.banner);
            clipRounded(icon, dp(5));
            LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(18), dp(18));
            icLp.setMarginEnd(dp(8));
            chip.addView(icon, icLp);
            chip.addView(label, new LinearLayout.LayoutParams(-2, -2));
            chip.setOnFocusChangeListener((v, f) -> label.setTextColor(f ? INK : ALABASTER));
            chip.setOnClickListener(v -> appAdapter.launchEntry(entry));
        } else {
            TextView gridGlyph = text("⊞", 14, TEXT_MID);
            LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(-2, -2);
            gLp.setMarginEnd(dp(7));
            chip.addView(gridGlyph, gLp);
            chip.addView(label, new LinearLayout.LayoutParams(-2, -2));
            chip.setOnFocusChangeListener((v, f) -> {
                gridGlyph.setTextColor(f ? INK : TEXT_MID);
                label.setTextColor(f ? INK : ALABASTER);
            });
            chip.setOnClickListener(v -> switchMode(MODE_APPS, true));
        }

        chip.setOnKeyListener((v, key, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (index > 0) appStripButtons.get(index - 1).requestFocus();
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (index < appStripButtons.size() - 1) appStripButtons.get(index + 1).requestFocus();
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_UP) { focusStage(); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) { focusDockActive(); return true; }
            return false;
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(32));
        lp.setMargins(dp(4), 0, dp(4), 0);
        chip.setLayoutParams(lp);
        return chip;
    }

    private void refreshResumePeek() {
        List<NuvioProgress.Item> items = nuvio.items(false);
        if (items.isEmpty()) {
            peekItem = null;
            resumePeek.setVisibility(GONE);
            return;
        }
        peekItem = items.get(0);
        int pct = Math.max(0, peekItem.percent());
        resumePeekBadge.setText(activity.getString(R.string.scene_resume_badge, pct));
        resumePeekTitle.setText(peekItem.name);
        String sub = peekItem.episodeLabel();
        if (peekItem.minutesLeft() > 0) sub += (sub.isEmpty() ? "" : " · ") + activity.getString(R.string.nuvio_minutes_left, peekItem.minutesLeft());
        resumePeekSub.setText(sub);
        resumePeekProgress.setProgress(pct);
        repository.poster(peekItem.poster, resumePeekPoster);
        resumePeek.setVisibility(VISIBLE);
    }

    private void refreshHomeHero() {
        // Pick the richest featured candidate: Nuvio Catalogs → Discover → Trending → Library
        CatalogItem picked = null;
        int pickedSrc = CatalogSource.TRENDING;
        for (int src : new int[]{CatalogSource.NUVIO_CATALOGS, CatalogSource.RECENT, CatalogSource.TRENDING}) {
            RecommendationRepository.Feed f = repository.feed(src, showSeries);
            List<CatalogItem> list = showSeries ? f.shows : f.movies;
            if (!list.isEmpty()) { picked = list.get(0); pickedSrc = src; break; }
        }
        if (picked == null) {
            List<CatalogItem> lib = nuvio.library(showSeries);
            if (!lib.isEmpty()) { picked = lib.get(0); pickedSrc = CatalogSource.LIBRARY; }
        }
        if (picked == null) {
            homeTitle.setText("Neovia");
            homeMeta.setText("");
            homeSynopsis.setText(nuvio.connected() ? "" : activity.getString(R.string.nuvio_setup));
            homeRatingsRow.removeAllViews();
            return;
        }
        featuredItem = picked;
        featuredSource = pickedSrc;
        homeBadge.setText(pickedSrc == CatalogSource.LIBRARY || pickedSrc == CatalogSource.NUVIO_CATALOGS
                ? "Nuvio" : activity.getString(R.string.scene_featured));
        homeTitle.setText(picked.name);
        homeMeta.setText(cleanMeta(picked));
        homeSynopsis.setText(picked.description);
        homeSynopsis.setVisibility(picked.description.isEmpty() ? GONE : VISIBLE);
        renderRatingPills(homeRatingsRow, picked, false);
        loadBackdrop(picked);
        requestRatings(picked, false);
    }

    private void refreshBrowse() {
        resumeMap.clear();
        tvMap.clear();
        emptyBox.setVisibility(GONE);
        browseList.setVisibility(VISIBLE);
        browsePreviewTitle.setVisibility(VISIBLE);
        browsePreviewMeta.setVisibility(VISIBLE);
        browsePreviewSynopsis.setVisibility(VISIBLE);
        browseRatingsRow.setVisibility(VISIBLE);

        if (mode == MODE_APPS) {
            browseHeading.setText(R.string.scene_apps_title);
            List<AppAdapter.Entry> apps = appAdapter.displayedApps();
            browseCount.setText(apps.size() + " applis");
            browsePreviewTitle.setVisibility(GONE);
            browsePreviewMeta.setVisibility(GONE);
            browsePreviewSynopsis.setVisibility(GONE);
            browseRatingsRow.setVisibility(GONE);
            setListLayout(false, true);
            browseAdapter.setApps(apps);
            return;
        }

        if (mode == MODE_CHANNELS) {
            browseHeading.setText(R.string.scene_channels_recent);
            List<TvProgram> programs = tv.items(false, "");
            List<CatalogItem> cards = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (TvProgram p : programs) {
                if (!isLiveChannelRow(p)) continue;
                if (!seen.add(p.name + "|" + p.channel)) continue;
                try {
                    cards.add(new CatalogItem(new JSONObject().put("id", p.key).put("type", "tv")
                            .put("name", p.name).put("year", p.channel).put("poster", p.poster)));
                    tvMap.put(p.key, p);
                } catch (Exception ignored) { }
            }
            browseCount.setText(activity.getString(R.string.scene_channels_source));
            setListLayout(true, false);
            if (cards.isEmpty()) {
                showEmpty(!tv.permitted() ? activity.getString(R.string.reco_tv_permission)
                                : activity.getString(R.string.scene_channels_empty),
                        !tv.permitted() ? activity.getString(R.string.scene_grant_tv_permission)
                                : activity.getString(R.string.scene_open_nuvio),
                        () -> {
                            if (!tv.permitted()) activity.requestPermissions(new String[]{TvCatalog.PERMISSION}, TvCatalog.REQUEST_PERMISSION);
                            else openNuvioApp();
                        });
                browseAdapter.setCatalog(java.util.Collections.emptyList(), CatalogSource.TV);
            } else {
                browseAdapter.setCatalog(cards, CatalogSource.TV);
                previewBrowseItem(cards.get(0), CatalogSource.TV);
            }
            return;
        }

        int src = modeToSource(mode);
        List<CatalogItem> items = new ArrayList<>();
        if (mode == MODE_CONTINUE) {
            browseHeading.setText(R.string.nuvio_resume);
            for (NuvioProgress.Item it : nuvio.items(false)) {
                try {
                    String detail = it.episodeLabel();
                    if (it.minutesLeft() > 0) detail += (detail.isEmpty() ? "" : " · ") + activity.getString(R.string.nuvio_minutes_left, it.minutesLeft());
                    items.add(new CatalogItem(new JSONObject().put("id", it.id).put("type", it.type)
                            .put("name", it.name).put("poster", it.poster).put("year", detail)));
                    resumeMap.put(it.key(), it);
                } catch (Exception ignored) { }
            }
            setListLayout(true, false);
        } else if (mode == MODE_LIBRARY) {
            browseHeading.setText(R.string.reco_watchlist);
            items.addAll(nuvio.library(showSeries));
            setListLayout(false, false);
        } else {
            browseHeading.setText(mode == MODE_CATALOGS ? R.string.cinema_for_you
                    : mode == MODE_DISCOVER ? (repository.enhanced() ? R.string.reco_discover : R.string.reco_recent)
                    : R.string.reco_trending);
            RecommendationRepository.Feed f = repository.feed(src, showSeries);
            items.addAll(showSeries ? f.shows : f.movies);
            setListLayout(false, false);
        }

        browseCount.setText(activity.getString(R.string.scene_count_items, items.size()));
        if (items.isEmpty()) {
            boolean needLogin = !nuvio.connected() && (mode == MODE_CONTINUE || mode == MODE_LIBRARY || mode == MODE_CATALOGS);
            showEmpty(activity.getString(needLogin ? R.string.nuvio_setup
                            : mode == MODE_LIBRARY ? R.string.reco_watchlist_empty
                            : mode == MODE_CONTINUE ? R.string.nuvio_resume_empty : R.string.reco_empty),
                    activity.getString(needLogin ? R.string.nuvio_connect : R.string.reco_refresh),
                    () -> {
                        if (needLogin) nuvio.connect();
                        else if (mode == MODE_CONTINUE || mode == MODE_LIBRARY) nuvio.refresh(AccountRefresh.Trigger.FORCE);
                        else repository.refresh(src, true);
                    });
            browseAdapter.setCatalog(java.util.Collections.emptyList(), src);
        } else {
            browseAdapter.setCatalog(items, src);
            int idx = Math.min(lastBrowsePos, items.size() - 1);
            previewBrowseItem(items.get(idx), src);
        }
    }

    private void setListLayout(boolean landscape, boolean apps) {
        int h = apps ? dp(148) : landscape ? dp(162) : dp(200);
        ViewGroup.LayoutParams lp = browseList.getLayoutParams();
        if (lp.height != h) { lp.height = h; browseList.setLayoutParams(lp); }
        browseAdapter.configure(landscape, apps);
    }

    private void showEmpty(String msg, String actionLabel, Runnable action) {
        browseList.setVisibility(GONE);
        browsePreviewTitle.setVisibility(GONE);
        browsePreviewMeta.setVisibility(GONE);
        browsePreviewSynopsis.setVisibility(GONE);
        browseRatingsRow.setVisibility(GONE);
        emptyText.setText(msg);
        emptyActionBtn.setText(actionLabel);
        emptyActionBtn.setOnClickListener(v -> action.run());
        emptyBox.setVisibility(VISIBLE);
    }

    private void previewBrowseItem(CatalogItem item, int src) {
        browsePreviewTitle.setText(item.name);
        String meta = cleanMeta(item);
        browsePreviewMeta.setText(meta);
        browsePreviewMeta.setVisibility(meta.isEmpty() ? GONE : VISIBLE);
        browsePreviewSynopsis.setText(item.description);
        browsePreviewSynopsis.setVisibility(item.description.isEmpty() ? GONE : VISIBLE);
        renderRatingPills(browseRatingsRow, item, true);
        loadBackdrop(item);
        requestRatings(item, true);
    }

    private void renderRatingPills(LinearLayout target, CatalogItem item, boolean compact) {
        target.removeAllViews();
        RatingData cached = ratings.cached(item.type, item.id);
        if (cached == null) {
            if (RatingData.positiveScore(item.rating)) {
                target.addView(makeRatingChip("IMDb " + item.rating, compact));
            }
            target.setVisibility(target.getChildCount() > 0 ? VISIBLE : GONE);
            return;
        }
        List<RatingData.Cell> cells = cached.cells(
                activity.getResources().getConfiguration().getLocales().get(0),
                activity.getString(R.string.ratings_votes),
                activity.getString(R.string.ratings_reviews_short));
        for (int i = 0; i < Math.min(4, cells.size()); i++) {
            RatingData.Cell c = cells.get(i);
            target.addView(makeRatingChip(c.name + "  " + c.score, compact));
        }
        target.setVisibility(target.getChildCount() > 0 ? VISIBLE : GONE);
    }

    private TextView makeRatingChip(String label, boolean compact) {
        TextView chip = text(label, compact ? 11 : 12, ALABASTER);
        chip.setFontVariationSettings("'wght' 500");
        chip.setPadding(dp(compact ? 10 : 12), dp(compact ? 4 : 6), dp(compact ? 10 : 12), dp(compact ? 4 : 6));
        chip.setBackground(pillSurface(0xB80A0E16, GLASS_STROKE));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = dp(8);
        chip.setLayoutParams(lp);
        return chip;
    }

    private void loadBackdrop(CatalogItem item) {
        String key = item.type + ":" + item.id;
        if (key.equals(lastArtKey)) return;
        lastArtKey = key;
        if (artworkTask != null) removeCallbacks(artworkTask);
        if (item.id.matches("tt[0-9]+")) {
            final String expected = key;
            artworkTask = () -> {
                if (!closed && expected.equals(lastArtKey)) {
                    repository.artwork("https://images.metahub.space/background/medium/" + item.id + "/img",
                            stageArtwork, dp(960), dp(540), animations && !reducedMotion, 1f);
                }
            };
            postDelayed(artworkTask, 180);
        }
    }

    private void requestRatings(final CatalogItem item, final boolean forBrowse) {
        if (ratingTask != null) removeCallbacks(ratingTask);
        if (ratings.cached(item.type, item.id) != null || !ratings.configured()) return;
        final String expected = item.type + ":" + item.id;
        ratingTask = () -> {
            if (closed || !expected.equals(lastArtKey)) return;
            ratings.request(item.type, item.id, data -> {
                if (closed || !expected.equals(lastArtKey)) return;
                renderRatingPills(forBrowse ? browseRatingsRow : homeRatingsRow, item, forBrowse);
            });
        };
        postDelayed(ratingTask, 600);
    }

    private void openItem(CatalogItem item, int src) {
        if (src == CatalogSource.CONTINUE) {
            NuvioProgress.Item r = resumeMap.get(item.type + ":" + item.id);
            if (r == null) return;
            try { activity.startActivity(NuvioLinks.resumeIntent(activity.getPackageManager(), r)); }
            catch (Exception ignored) { Toast.makeText(activity, R.string.reco_open_error, Toast.LENGTH_SHORT).show(); }
            return;
        }
        if (src == CatalogSource.TV) {
            TvProgram p = tvMap.get(item.id);
            if (p != null) {
                try {
                    Intent launch = TvCatalog.intent(p);
                    activity.startActivity(launch);
                    // Nuvio + IPTV 1.2.0 ignores nuvio://livetv/channel/* on cold-start onCreate;
                    // re-delivering via onNewIntent once started opens the selected channel directly.
                    if ("com.nuvio.livetv".equals(p.owner)
                            && p.intent != null && p.intent.startsWith("nuvio://livetv/")) {
                        cancelChannelRetry();
                        final Intent retry = new Intent(launch);
                        retryChannelTask = () -> {
                            retryChannelTask = null;
                            if (closed) return;
                            try { activity.getApplicationContext().startActivity(retry); }
                            catch (Exception ignored) { }
                        };
                        retryHandler.postDelayed(retryChannelTask, 7500);
                    }
                }
                catch (Exception ignored) { Toast.makeText(activity, R.string.reco_open_error, Toast.LENGTH_SHORT).show(); }
            }
            return;
        }
        try { activity.startActivity(NuvioLinks.detailIntent(activity.getPackageManager(), item.type, item.id)); }
        catch (Exception ignored) { Toast.makeText(activity, R.string.reco_open_error, Toast.LENGTH_SHORT).show(); }
    }

    private void openNuvioApp() {
        Intent launch = activity.getPackageManager().getLeanbackLaunchIntentForPackage("com.nuvio.tv");
        if (launch == null) launch = activity.getPackageManager().getLaunchIntentForPackage("com.nuvio.tv");
        if (launch == null) launch = activity.getPackageManager().getLeanbackLaunchIntentForPackage("com.nuvio.livetv");
        if (launch != null) {
            try { activity.startActivity(launch); } catch (Exception ignored) { }
        }
    }

    private static boolean isLiveChannelRow(TvProgram p) {
        if (!"com.nuvio.livetv".equals(p.owner)) return false;
        String ch = p.channel == null ? "" : p.channel.toLowerCase(Locale.ROOT);
        String intent = p.intent == null ? "" : p.intent.toLowerCase(Locale.ROOT);
        if (ch.contains("continuer") || ch.contains("continue") || ch.contains("reprendre")
                || ch.contains("watch next") || ch.contains("up next")
                || ch.contains("movie") || ch.contains("film")
                || ch.contains("series") || ch.contains("série") || ch.contains("serie")
                || ch.contains("biblioth") || ch.contains("library")
                || ch.contains("catalog") || ch.contains("popular")
                || ch.contains("trending") || ch.contains("tendance")
                || ch.contains("discover") || ch.contains("découvr") || ch.contains("decouvr")) {
            return false;
        }
        return intent.startsWith("nuvio://livetv/");
    }

    private int modeToSource(int m) {
        switch (m) {
            case MODE_CONTINUE: return CatalogSource.CONTINUE;
            case MODE_LIBRARY: return CatalogSource.LIBRARY;
            case MODE_CATALOGS: return CatalogSource.NUVIO_CATALOGS;
            case MODE_DISCOVER: return CatalogSource.RECENT;
            case MODE_TRENDING: return CatalogSource.TRENDING;
            case MODE_CHANNELS: return CatalogSource.TV;
            default: return CatalogSource.TRENDING;
        }
    }

    private String cleanMeta(CatalogItem item) {
        String year = item.year == null || "null".equalsIgnoreCase(item.year.trim()) ? "" : item.year.trim();
        String genres = item.genreLabel();
        if (year.isEmpty()) return genres;
        if (genres.isEmpty()) return year;
        return year + "  ·  " + genres;
    }

    private TextView makeTopToggle(int labelRes, final boolean isSeries) {
        TextView p = text(activity.getString(labelRes), 12, TEXT_MID);
        p.setFontVariationSettings("'wght' 600");
        p.setGravity(Gravity.CENTER);
        p.setPadding(dp(15), dp(6), dp(15), dp(6));
        p.setFocusable(true);
        p.setClickable(true);
        p.setBackground(dockPillBackground());
        p.setOnClickListener(v -> {
            if (showSeries == isSeries) return;
            showSeries = isSeries;
            activity.getSharedPreferences("recommendations", 0).edit().putBoolean("series", isSeries).apply();
            paintTopToggle();
            if (mode == MODE_HOME) refreshHomeHero();
            else refreshBrowse();
        });
        p.setOnFocusChangeListener((v, f) -> paintTopToggle());
        p.setOnKeyListener((v, key, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (!isSeries) seriesPill.requestFocus();
                else menuButton.requestFocus();
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_LEFT && isSeries) { moviesPill.requestFocus(); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) { focusStage(); return true; }
            return key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_LEFT;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(30));
        if (!isSeries) lp.rightMargin = dp(2);
        p.setLayoutParams(lp);
        return p;
    }

    private void paintTopToggle() {
        moviesPill.setSelected(!showSeries);
        seriesPill.setSelected(showSeries);
        moviesPill.setTextColor(moviesPill.hasFocus() ? INK : !showSeries ? ALABASTER : TEXT_MID);
        seriesPill.setTextColor(seriesPill.hasFocus() ? INK : showSeries ? ALABASTER : TEXT_MID);
    }

    private void paintDock() {
        for (int i = 0; i < dockButtons.length; i++) {
            TextView b = dockButtons[i];
            boolean selected = dockModes[i] == mode;
            b.setSelected(selected);
            b.setTextColor(b.hasFocus() ? INK : selected ? ALABASTER : TEXT_MID);
        }
    }

    private TextView makeCtaButton(String label, boolean primary) {
        TextView b = text(label, 14, primary ? INK : ALABASTER);
        b.setFontVariationSettings("'wght' 650");
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(20), 0, dp(20), 0);
        b.setFocusable(true);
        b.setClickable(true);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused},
                HomeAppearance.surface(dp(20), ALABASTER, dp(2), ALABASTER));
        bg.addState(new int[]{},
                primary ? HomeAppearance.surface(dp(20), 0xE6F1F5F9, 0, 0) : glass(dp(20)));
        b.setBackground(bg);
        b.setOnFocusChangeListener((v, f) -> {
            b.setTextColor(f || primary ? INK : ALABASTER);
            v.animate().cancel();
            float s = f && animations ? 1.05f : 1f;
            if (animations) v.animate().scaleX(s).scaleY(s).setDuration(reducedMotion ? Motion.REDUCED_MS : Motion.FOCUS_MS).start();
            else { v.setScaleX(1f); v.setScaleY(1f); }
        });
        return b;
    }

    private GradientDrawable glass(float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(radius);
        d.setColor(GLASS_FILL);
        d.setStroke(Math.max(1, dp(1)), GLASS_STROKE);
        return d;
    }

    private GradientDrawable pillSurface(int color, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(12));
        d.setColor(color);
        if (stroke != 0) d.setStroke(Math.max(1, dp(1)), stroke);
        return d;
    }

    private StateListDrawable dockPillBackground() {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, HomeAppearance.surface(dp(18), ALABASTER, 0, 0));
        s.addState(new int[]{android.R.attr.state_selected}, HomeAppearance.surface(dp(18), 0x26FFFFFF, Math.max(1, dp(1)), 0x44FFFFFF));
        s.addState(new int[]{}, HomeAppearance.surface(dp(18), 0, 0, 0));
        return s;
    }

    private StateListDrawable appChipBackground() {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, HomeAppearance.surface(dp(16), ALABASTER, 0, 0));
        s.addState(new int[]{}, glass(dp(16)));
        return s;
    }

    private StateListDrawable circleFocusBackground() {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, HomeAppearance.surface(dp(19), ALABASTER, 0, 0));
        s.addState(new int[]{}, glass(dp(19)));
        return s;
    }

    private StateListDrawable peekBackground() {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, HomeAppearance.surface(dp(16), 0xE6141A24, Math.max(2, dp(2)), ALABASTER));
        s.addState(new int[]{}, glass(dp(16)));
        return s;
    }

    private void clipRounded(View view, final float radius) {
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        view.setClipToOutline(true);
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(String value, int sp, int color) {
        TextView t = new TextView(activity);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(font);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** Single pre-baked OLED cinema vignette (leaves upper-center open, melts smoothly to #06080C). */
    private static final class ScrimView extends View {
        private static final int MW = 240, MH = 135;
        private final Bitmap mask;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect dst = new Rect();

        ScrimView(android.content.Context ctx) {
            super(ctx);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            mask = Bitmap.createBitmap(MW, MH, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(mask);
            Paint p = new Paint();
            p.setShader(new LinearGradient(0, 0, MW, 0,
                    new int[]{0xEE06080C, 0xB806080C, 0x4506080C, 0x0006080C},
                    new float[]{0f, 0.28f, 0.56f, 0.90f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, MW, MH, p);
            p.setShader(new LinearGradient(0, 0, 0, MH,
                    new int[]{0x9906080C, 0x1006080C, 0x7006080C, 0xEE06080C, 0xFF06080C},
                    new float[]{0f, 0.24f, 0.54f, 0.80f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, MW, MH, p);
        }

        @Override protected void onDraw(Canvas canvas) {
            dst.set(0, 0, getWidth(), getHeight());
            canvas.drawBitmap(mask, null, dst, paint);
        }
    }

    // ---- Browse Carousel Adapter -------------------------------------------------------------------

    private final class BrowseAdapter extends RecyclerView.Adapter<BrowseHolder> {
        private final List<CatalogItem> catalog = new ArrayList<>();
        private final List<AppAdapter.Entry> apps = new ArrayList<>();
        private int source;
        private boolean landscape, isApps;

        void configure(boolean landscape, boolean isApps) {
            this.landscape = landscape;
            this.isApps = isApps;
        }

        void setCatalog(List<CatalogItem> items, int source) {
            int cap = Math.min(items.size(), 40);
            StringBuilder sig = new StringBuilder().append(source).append(':');
            for (int i = 0; i < cap; i++) sig.append(items.get(i).id).append('|');
            String next = sig.toString();
            if (next.equals(lastBrowseSig) && !isApps) return;
            boolean hadFocus = browseList.hasFocus();
            lastBrowseSig = next;
            this.source = source;
            this.isApps = false;
            apps.clear();
            catalog.clear();
            for (int i = 0; i < cap; i++) catalog.add(items.get(i));
            notifyDataSetChanged();
            if (hadFocus && !catalog.isEmpty()) focusBrowseCard(lastBrowsePos);
        }

        void setApps(List<AppAdapter.Entry> list) {
            StringBuilder sig = new StringBuilder("apps:");
            for (AppAdapter.Entry e : list) sig.append(e.pkg).append('|');
            String next = sig.toString();
            if (next.equals(lastBrowseSig) && isApps) return;
            boolean hadFocus = browseList.hasFocus();
            lastBrowseSig = next;
            this.isApps = true;
            catalog.clear();
            apps.clear();
            apps.addAll(list);
            notifyDataSetChanged();
            if (hadFocus && !apps.isEmpty()) focusBrowseCard(lastBrowsePos);
        }

        @Override public int getItemCount() { return isApps ? apps.size() : catalog.size(); }

        @NonNull @Override public BrowseHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new BrowseHolder();
        }

        @Override public void onBindViewHolder(@NonNull BrowseHolder h, int position) {
            int cardW = dp(isApps ? 182 : landscape ? 210 : 118);
            int imgH = dp(isApps ? 102 : landscape ? 118 : 164);
            ViewGroup.LayoutParams lp = h.itemView.getLayoutParams();
            if (lp.width != cardW) { lp.width = cardW; h.itemView.setLayoutParams(lp); }
            ViewGroup.LayoutParams flp = h.frame.getLayoutParams();
            if (flp.height != imgH) { flp.height = imgH; h.frame.setLayoutParams(flp); }

            if (isApps) {
                AppAdapter.Entry e = apps.get(position);
                h.boundApp = e;
                h.boundItem = null;
                h.progress.setVisibility(GONE);
                h.caption.setText(e.label);
                h.caption.setVisibility(VISIBLE);
                if (e.banner != null) {
                    h.image.setImageDrawable(e.banner);
                    h.image.setVisibility(VISIBLE);
                    h.icon.setVisibility(GONE);
                } else {
                    h.image.setImageDrawable(null);
                    h.image.setVisibility(GONE);
                    h.icon.setImageDrawable(e.icon);
                    h.icon.setVisibility(VISIBLE);
                }
            } else {
                CatalogItem item = catalog.get(position);
                h.boundItem = item;
                h.boundApp = null;
                h.icon.setVisibility(GONE);
                h.image.setVisibility(VISIBLE);
                if (source == CatalogSource.TV && "tv".equals(item.type)) {
                    repository.localPoster(item.poster, h.image);
                } else {
                    repository.poster(item.poster, h.image);
                }
                h.caption.setText(item.name);
                h.caption.setVisibility(VISIBLE);
                if (source == CatalogSource.CONTINUE) {
                    NuvioProgress.Item r = resumeMap.get(item.type + ":" + item.id);
                    int pct = r != null ? r.percent() : -1;
                    h.progress.setVisibility(pct >= 0 ? VISIBLE : GONE);
                    if (pct >= 0) h.progress.setProgress(pct);
                } else {
                    h.progress.setVisibility(GONE);
                }
            }
        }
    }

    private final class BrowseHolder extends RecyclerView.ViewHolder {
        final FrameLayout frame;
        final ImageView image, icon;
        final ProgressBar progress;
        final TextView caption;
        CatalogItem boundItem;
        AppAdapter.Entry boundApp;

        BrowseHolder() {
            super(new LinearLayout(activity));
            LinearLayout root = (LinearLayout) itemView;
            root.setOrientation(LinearLayout.VERTICAL);
            RecyclerView.LayoutParams rlp = new RecyclerView.LayoutParams(dp(148), -2);
            rlp.rightMargin = dp(14);
            root.setLayoutParams(rlp);
            root.setFocusable(true);
            root.setClickable(true);

            frame = new FrameLayout(activity);
            frame.setBackgroundColor(0xFF11161F);
            clipRounded(frame, dp(12));
            StateListDrawable border = new StateListDrawable();
            border.addState(new int[]{android.R.attr.state_focused},
                    HomeAppearance.surface(dp(12), 0, Math.max(2, dp(2.5f)), ALABASTER));
            border.addState(new int[]{},
                    HomeAppearance.surface(dp(12), 0, Math.max(1, dp(1f)), 0x1FFFFFFF));
            frame.setForeground(border);
            frame.setDuplicateParentStateEnabled(true);

            image = new ImageView(activity);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            frame.addView(image, new LayoutParams(-1, -1));

            icon = new ImageView(activity);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon.setVisibility(GONE);
            frame.addView(icon, new LayoutParams(dp(48), dp(48), Gravity.CENTER));

            progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
            progress.setMax(100);
            progress.setProgressTintList(ColorStateList.valueOf(ALABASTER));
            progress.setProgressBackgroundTintList(ColorStateList.valueOf(0x55FFFFFF));
            progress.setVisibility(GONE);
            frame.addView(progress, new LayoutParams(-1, dp(3), Gravity.BOTTOM));

            root.addView(frame, new LinearLayout.LayoutParams(-1, dp(206)));

            caption = text("", 12, TEXT_MID);
            caption.setSingleLine(true);
            caption.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(-1, -2);
            cLp.topMargin = dp(6);
            root.addView(caption, cLp);

            root.setOnClickListener(v -> {
                if (boundApp != null) appAdapter.launchEntry(boundApp);
                else if (boundItem != null) openItem(boundItem, browseAdapter.source);
            });
            root.setOnLongClickListener(v -> {
                if (boundItem != null && browseAdapter.source != CatalogSource.CONTINUE && browseAdapter.source != CatalogSource.TV) {
                    openFeedback.accept(boundItem);
                    return true;
                }
                return false;
            });
            root.setOnKeyListener((v, key, ev) -> {
                if (ContextMenuKeys.isContextMenuKey(key)
                        && boundItem != null
                        && browseAdapter.source != CatalogSource.CONTINUE
                        && browseAdapter.source != CatalogSource.TV) {
                    if (ContextMenuKeys.isTrigger(ev)) openFeedback.accept(boundItem);
                    return true;
                }
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                int pos = getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION) return false;
                if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (pos > 0) focusBrowseCard(pos - 1);
                    return true;
                }
                if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (pos < browseAdapter.getItemCount() - 1) focusBrowseCard(pos + 1);
                    return true;
                }
                if (key == KeyEvent.KEYCODE_DPAD_UP) { (showSeries ? seriesPill : moviesPill).requestFocus(); return true; }
                if (key == KeyEvent.KEYCODE_DPAD_DOWN) { focusAppStrip(); return true; }
                return false;
            });
            root.setOnFocusChangeListener((v, focused) -> {
                caption.setTextColor(focused ? ALABASTER : TEXT_MID);
                frame.animate().cancel();
                float s = focused && animations ? 1.05f : 1f;
                if (animations) {
                    frame.animate().scaleX(s).scaleY(s).translationY(focused ? -dp(4) : 0f)
                            .setDuration(reducedMotion ? Motion.REDUCED_MS : Motion.FOCUS_MS)
                            .setInterpolator(DECEL).start();
                } else {
                    frame.setScaleX(1f); frame.setScaleY(1f); frame.setTranslationY(0f);
                }
                if (focused) {
                    int pos = getBindingAdapterPosition();
                    if (pos != RecyclerView.NO_POSITION) lastBrowsePos = pos;
                    if (boundItem != null) previewBrowseItem(boundItem, browseAdapter.source);
                }
            });
        }
    }
}
