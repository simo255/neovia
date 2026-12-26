package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import java.util.List;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Editorial title details and clean compact ratings strip above the poster showcase. */
final class CinemaPreview extends LinearLayout {
    private static final int MAX_RATINGS = 4;

    private final TextView title, meta, summary;
    private final LinearLayout ratingsRow;
    private final RatingSlot[] ratingSlots = new RatingSlot[MAX_RATINGS];
    private String ratingsSignature = "";
    private boolean animate;
    private String selected = "";

    private static final class RatingSlot {
        final LinearLayout column;
        final ImageView logo;
        final TextView score, count;
        int currentIcon;

        RatingSlot(LinearLayout column, ImageView logo, TextView score, TextView count) {
            this.column = column;
            this.logo = logo;
            this.score = score;
            this.count = count;
        }
    }

    void motion(boolean enabled, boolean reduced) { animate = enabled && !reduced; }

    CinemaPreview(Context context) {
        super(context);
        setOrientation(VERTICAL); setGravity(Gravity.BOTTOM);
        setPadding(dp(4), dp(4), dp(16), dp(12));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);

        title = label(32, 0xFFFFFFFF); title.setMaxLines(1);
        title.setFontVariationSettings("'wght' 650"); title.setLetterSpacing(-0.022f);
        LayoutParams heading = new LayoutParams(-1, -2); heading.bottomMargin = dp(6);
        addView(title, heading);

        meta = label(13, 0xFFC8D0DC); meta.setMaxLines(1);
        meta.setLetterSpacing(0.01f);
        LayoutParams metaParams = new LayoutParams(-1, -2); metaParams.bottomMargin = dp(8);
        addView(meta, metaParams);

        summary = label(15, 0xFFB0BAC8); summary.setMaxLines(2);
        summary.setLineSpacing(dp(3), 1f);
        LayoutParams body = new LayoutParams(-1, -2);
        addView(summary, body);

        ratingsRow = new LinearLayout(context); ratingsRow.setOrientation(HORIZONTAL);
        ratingsRow.setGravity(Gravity.CENTER_VERTICAL);
        ratingsRow.setVisibility(GONE);
        LayoutParams ratingsParams = new LayoutParams(-2, -2); ratingsParams.topMargin = dp(12);
        addView(ratingsRow, ratingsParams);
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView label(int size, int color) {
        TextView view = new TextView(getContext());
        view.setTextSize(size); view.setTextColor(color); view.setIncludeFontPadding(false);
        view.setTypeface(getResources().getFont(R.font.outfit), Typeface.NORMAL);
        view.setFontVariationSettings("'wght' 450");
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    private RatingSlot ratingSlot(int index) {
        RatingSlot slot = ratingSlots[index];
        if (slot != null) return slot;
        LinearLayout column = new LinearLayout(getContext()); column.setOrientation(VERTICAL);
        column.setPadding(0, 0, dp(22), 0);
        LinearLayout primary = new LinearLayout(getContext());
        primary.setOrientation(HORIZONTAL); primary.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(getContext());
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setVisibility(GONE);
        primary.addView(logo, new LayoutParams(dp(34), dp(18)));
        TextView score = label(15, 0xFFFFFFFF); score.setMaxLines(1);
        score.setFontVariationSettings("'wght' 550");
        score.setGravity(Gravity.CENTER_VERTICAL);
        primary.addView(score, new LayoutParams(-2, dp(20)));
        column.addView(primary, new LayoutParams(-2, dp(20)));
        TextView count = label(11, 0xFF8F9AA8); count.setMaxLines(1);
        LayoutParams countParams = new LayoutParams(-2, -2); countParams.topMargin = dp(2);
        column.addView(count, countParams);
        column.setVisibility(GONE);
        ratingsRow.addView(column, new LayoutParams(-2, -2));
        slot = new RatingSlot(column, logo, score, count);
        ratingSlots[index] = slot;
        return slot;
    }

    void show(CatalogItem item, String detail, List<RatingData.Cell> ratings) {
        String key = item.type + ":" + item.id;
        boolean changed = !selected.equals(key);
        selected = key;
        if (!item.name.contentEquals(title.getText())) title.setText(item.name);
        String facts = detail;
        if (ratings.isEmpty() && RatingData.positiveScore(item.rating)) facts += (facts.isEmpty() ? "" : "   ·   ") + "★ " + item.rating;
        String genres = item.genreLabel();
        if (!genres.isEmpty()) facts += (facts.isEmpty() ? "" : "   ·   ") + genres;
        showRatings(ratings);
        if (!facts.contentEquals(meta.getText())) meta.setText(facts);
        meta.setVisibility(facts.isEmpty() ? INVISIBLE : VISIBLE);
        if (!item.description.contentEquals(summary.getText())) summary.setText(item.description);
        summary.setVisibility(item.description.isEmpty() ? GONE : VISIBLE);
        setVisibility(VISIBLE);
        if (changed) Motion.enter(this, dp(6), animate);
    }

    private void showRatings(List<RatingData.Cell> ratings) {
        int count = Math.min(ratings.size(), MAX_RATINGS);
        StringBuilder signature = new StringBuilder();
        for (int i = 0; i < count; i++) {
            RatingData.Cell cell = ratings.get(i);
            signature.append(cell.name).append('\n').append(cell.score).append('\n').append(cell.counts).append('\n');
        }
        String sig = signature.toString();
        if (!sig.equals(ratingsSignature)) {
            ratingsSignature = sig;
            for (int i = 0; i < count; i++) {
                RatingData.Cell cell = ratings.get(i);
                RatingSlot slot = ratingSlot(i);
                int icon, width;
                switch (cell.name) {
                    case "IMDb": icon = R.drawable.rating_imdb; width = 34; break;
                    case "TMDB": icon = R.drawable.rating_tmdb; width = 56; break;
                    case "Metacritic": icon = R.drawable.rating_metacritic; width = 18; break;
                    case "Letterboxd": icon = R.drawable.rating_letterboxd; width = 36; break;
                    default: icon = 0; width = 0;
                }
                if (icon != slot.currentIcon) {
                    slot.currentIcon = icon;
                    if (icon != 0) {
                        slot.logo.setImageResource(icon);
                        slot.logo.setContentDescription(cell.name);
                        slot.logo.setBackground(icon == R.drawable.rating_imdb
                                ? HomeAppearance.surface(dp(3), 0xFFF5C518, 0, 0) : null);
                        LayoutParams logoParams = (LayoutParams) slot.logo.getLayoutParams();
                        logoParams.width = dp(width);
                        slot.logo.setLayoutParams(logoParams);
                        slot.logo.setVisibility(VISIBLE);
                        slot.score.setPadding(dp(7), 0, 0, 0);
                    } else {
                        slot.logo.setImageDrawable(null);
                        slot.logo.setBackground(null);
                        slot.logo.setVisibility(GONE);
                        slot.score.setPadding(0, 0, 0, 0);
                    }
                }
                String scoreText = icon == 0 ? cell.name + "  " + cell.score : cell.score;
                if (!scoreText.contentEquals(slot.score.getText())) slot.score.setText(scoreText);
                if (!cell.counts.contentEquals(slot.count.getText())) slot.count.setText(cell.counts);
                slot.count.setVisibility(cell.counts.isEmpty() ? GONE : VISIBLE);
                slot.column.setVisibility(VISIBLE);
            }
            for (int i = count; i < MAX_RATINGS; i++) {
                if (ratingSlots[i] != null) ratingSlots[i].column.setVisibility(GONE);
            }
        }
        ratingsRow.setVisibility(count == 0 ? GONE : VISIBLE);
    }

    void clear() { Motion.reset(this); selected = ""; setVisibility(INVISIBLE); }

    /** A light shadow on the title complements the backdrop contrast mask without hurting GPU draw cost. */
    void wallpaperContrast() {
        title.setShadowLayer(dp(3), 0, dp(1), 0xB8000000);
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int height = MeasureSpec.getSize(heightMeasureSpec);
        int lines = ratingsRow.getVisibility() == VISIBLE ? 2 : height >= dp(148) ? 3 : 2;
        if (summary.getMaxLines() != lines) summary.setMaxLines(lines);
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

}
