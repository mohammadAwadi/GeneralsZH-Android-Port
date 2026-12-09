package com.generalsx.zerohour;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The floating cheat button ("GX") and its menu, drawn over the game.
 *
 * Hiding: "Hide button" at the bottom of the menu, or a long press on GX. The button then becomes a
 * thin, half-transparent tab on the nearest screen edge, at the button's height; one tap on the tab
 * brings the button back where it was, and the tab can be dragged along the edge (or across to the
 * other edge). While shown and left alone, the button fades to 40% and comes back on touch.
 *
 * Two kinds of visibility are kept apart: the engine's (none in multiplayer games,
 * {@link #setVisible}) and the player's (button or tab). The launcher's "Show cheat button" switch
 * ({@link #isEnabled}) decides whether the overlay is created at all.
 */
final class CheatOverlayView {

    static final String PREFS = "gx_cheat_overlay";
    static final String KEY_ENABLED = "enabled";
    static final String KEY_HIDDEN = "hidden";
    private static final String KEY_X = "x";
    private static final String KEY_Y = "y";
    private static final String KEY_TAB_RIGHT = "tab_right";
    private static final String KEY_TAB_Y = "tab_y";

    private static final long FADE_DELAY_MS = 4000;
    private static final float FADED_ALPHA = 0.4f;
    private static final int TAB_TOUCH_WIDTH_DP = 22;
    private static final int TAB_STRIP_WIDTH_DP = 6;
    private static final int TAB_HEIGHT_DP = 56;
    private static final int BUTTON_DP = 46;
    private static final int PANEL_DP = 226;
    private static final int PANEL_HEIGHT_DP = 300;

    // Native command numbers beyond the menu rows (AndroidCheatOverlay.cpp).
    private static final int PLAYERS_REQUEST = 100;
    private static final int LAST_MAN_STANDING_OFF = 101;
    private static final int LAST_MAN_STANDING_ON = 102;
    private static final int DIPLOMACY_BASE = 200;
    private static final int ENEMIES = 0;
    private static final int ALLIES = 2;

    // Indexes are the native command numbers (AndroidCheatOverlay.cpp): never reorder.
    private static final String[] COMMANDS = {
        "Toggle Special Power Delays",
        "Switch Teams",
        "Touch of Destruction",
        "Instant Build",
        "Deshroud",
        "Add Cash (+10,000)",
        "Give All Sciences",
        "Give Science Purchase Point",
        "Show Health",
        "Toggle Message Text",
        "Instant Build (All Players)"
    };

    private static final String[] ARABIC_COMMANDS = {
        "إلغاء مؤقت القدرات",
        "تبديل الفرق",
        "لمسة دمار",
        "البناء الفوري",
        "كشف الخريطة",
        "إضافة 10,000 نقداً",
        "منح جميع التقنيات",
        "منح نقطة شراء تقنية",
        "إظهار الصحة",
        "إظهار/إخفاء نص الرسائل",
        "البناء الفوري للجميع"
    };

    /** The menu's sections: English title, Arabic title, accent colour, commands. */
    private static final Object[][] SECTIONS = {
        { "ECONOMY", "الاقتصاد", 0xFF34D399, new int[] { 5, 7, 6 } },
        { "BUILD", "البناء", 0xFF60A5FA, new int[] { 3, 10 } },
        { "COMBAT", "القتال", 0xFFF87171, new int[] { 2, 0 } },
        { "DIPLOMACY", "الدبلوماسية", 0xFFC084FC, new int[] { 1 } },
        { "MAP & VIEW", "الخريطة والعرض", 0xFFFBBF24, new int[] { 4, 8, 9 } }
    };

    /** The launcher's "Show cheat button" switch; on unless turned off. */
    static boolean isEnabled(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, true);
    }

    static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    private final Activity activity;
    private final ViewGroup parent;
    private final SharedPreferences preferences;
    private final FrameLayout root;
    private final LinearLayout content;
    private final Button toggleButton;
    private final ScrollView scroll;
    private LinearLayout playersBox;

    /** The diplomacy matrix as the engine last sent it (updatePlayers). */
    private static final class Side {
        final int index;
        final int color;
        final boolean local;
        final String name;

        Side(int index, int color, boolean local, String name) {
            this.index = index;
            this.color = color;
            this.local = local;
            this.name = name;
        }
    }

    private final java.util.List<Side> sides = new java.util.ArrayList<>();
    private final java.util.Map<Integer, Integer> relations = new java.util.HashMap<>();
    private final java.util.Set<Integer> betrayed = new java.util.HashSet<>();
    private boolean lastManStanding;
    private int perspective = -1;   // the side whose relationships the list shows
    private final FrameLayout tab;
    private final View tabStrip;
    private final int touchSlop;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final RelativeLayout.LayoutParams rootParams;
    private final RelativeLayout.LayoutParams tabParams;
    private final FrameLayout.LayoutParams stripParams;

    private boolean engineVisible = true;
    private boolean userHidden;
    private boolean tabOnRight;
    private boolean menuOpen;

    private float downRawX;
    private float downRawY;
    private int startX;
    private int startY;
    private boolean dragging;
    private boolean longPressFired;

    private boolean tabDragging;
    private float tabDownRawX;
    private float tabDownRawY;
    private int tabStartY;

    private final Runnable fadeRunnable = new Runnable() {
        @Override
        public void run() {
            if (!menuOpen && root.getVisibility() == View.VISIBLE) {
                root.animate().alpha(FADED_ALPHA).setDuration(300).start();
            }
        }
    };

    private final Runnable longPressRunnable = new Runnable() {
        @Override
        public void run() {
            if (dragging) {
                return;
            }
            longPressFired = true;
            toggleButton.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            hide();
        }
    };

    CheatOverlayView(Activity activity, ViewGroup parent) {
        this.activity = activity;
        this.parent = parent;
        this.preferences = activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE);
        this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        this.userHidden = preferences.getBoolean(KEY_HIDDEN, false);
        this.tabOnRight = preferences.getBoolean(KEY_TAB_RIGHT, false);

        root = new FrameLayout(activity);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        // Room for the shadows, which are drawn outside the views.
        content.setPadding(dp(6), dp(6), dp(6), dp(10));

        // The floating button: a round gradient badge with a thin light ring and a soft shadow.
        toggleButton = new Button(activity);
        toggleButton.setText("GX");
        toggleButton.setTextColor(Color.WHITE);
        toggleButton.setTextSize(12);
        toggleButton.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        toggleButton.setLetterSpacing(0.08f);
        toggleButton.setAllCaps(false);
        toggleButton.setPadding(0, 0, 0, 0);
        toggleButton.setStateListAnimator(null);
        toggleButton.setBackground(buttonBackground(false));
        toggleButton.setElevation(dp(8));
        LinearLayout.LayoutParams toggleParams =
                new LinearLayout.LayoutParams(dp(BUTTON_DP), dp(BUTTON_DP));
        toggleParams.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(toggleButton, toggleParams);

        // The menu: a dark, rounded "glass" card.
        // As tall as its content, up to PANEL_HEIGHT_DP: folded sections make the card shorter.
        scroll = new ScrollView(activity) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                super.onMeasure(widthMeasureSpec,
                        MeasureSpec.makeMeasureSpec(dp(PANEL_HEIGHT_DP), MeasureSpec.AT_MOST));
            }
        };
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        GradientDrawable panel = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { 0xF21B2230, 0xF20E131B });
        panel.setCornerRadius(dp(18));
        panel.setStroke(dp(1), 0x33FFFFFF);
        scroll.setBackground(panel);
        scroll.setElevation(dp(12));
        scroll.setClipToOutline(true);
        scroll.setVisibility(View.GONE);

        LinearLayout commands = new LinearLayout(activity);
        commands.setOrientation(LinearLayout.VERTICAL);
        commands.setPadding(dp(10), dp(12), dp(10), dp(8));

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(4), 0, dp(4), dp(6));
        TextView title = new TextView(activity);
        title.setText("CHEATS  ·  الغش");
        title.setTextColor(Color.WHITE);
        title.setTextSize(13);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        title.setLetterSpacing(0.06f);
        header.addView(title);
        TextView subtitle = new TextView(activity);
        subtitle.setText("Generals Zero Hour");
        subtitle.setTextColor(0x99FFFFFF);
        subtitle.setTextSize(9);
        header.addView(subtitle);
        commands.addView(header);

        // Every section folds: its header opens and closes it, and the choice is remembered.
        for (Object[] section : SECTIONS) {
            int accent = (Integer) section[2];
            String key = (String) section[0];
            LinearLayout body = new LinearLayout(activity);
            body.setOrientation(LinearLayout.VERTICAL);
            commands.addView(sectionHeader(key, (String) section[1], accent, body));
            commands.addView(body, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if ("DIPLOMACY".equals(key)) {
                // One row per side, filled by the engine (updatePlayers) each time the menu opens.
                playersBox = new LinearLayout(activity);
                playersBox.setOrientation(LinearLayout.VERTICAL);
                playersBox.setTag("players");
                body.addView(playersBox, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                showPlayersMessage("Loading players…", "جارٍ تحميل اللاعبين…");
            }
            for (int command : (int[]) section[3]) {
                final int index = command;
                View row = menuRow(COMMANDS[index], ARABIC_COMMANDS[index], accent);
                row.setOnClickListener(v -> sendCommand(index));
                body.addView(row, menuRowParams());
            }
        }

        View divider = new View(activity);
        divider.setBackgroundColor(0x22FFFFFF);
        LinearLayout.LayoutParams dividerParams =
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        dividerParams.topMargin = dp(8);
        dividerParams.bottomMargin = dp(8);
        commands.addView(divider, dividerParams);

        View hideRow = menuRow("Hide button", "إخفاء الزر", 0xFF94A3B8);
        hideRow.setOnClickListener(v -> hide());
        commands.addView(hideRow, menuRowParams());

        TextView signature = new TextView(activity);
        signature.setText("Cheat menu by Mohammad Alwadi");
        signature.setTextColor(0x66FFFFFF);
        signature.setTextSize(8);
        signature.setGravity(Gravity.CENTER);
        signature.setPadding(dp(6), dp(8), dp(6), dp(2));
        commands.addView(signature);

        scroll.addView(commands);
        LinearLayout.LayoutParams scrollParams =
                new LinearLayout.LayoutParams(dp(PANEL_DP), ViewGroup.LayoutParams.WRAP_CONTENT);
        scrollParams.topMargin = dp(8);
        content.addView(scroll, scrollParams);

        // A fixed width, the open menu's: dragging keeps the whole menu on screen, not just the button.
        final int rootWidth = dp(PANEL_DP + 12);
        root.addView(content, new FrameLayout.LayoutParams(
                rootWidth, ViewGroup.LayoutParams.WRAP_CONTENT));
        rootParams = new RelativeLayout.LayoutParams(
                rootWidth, ViewGroup.LayoutParams.WRAP_CONTENT);

        rootParams.leftMargin = preferences.getInt(KEY_X, dp(12));
        rootParams.topMargin = preferences.getInt(KEY_Y, dp(100));

        parent.addView(root, rootParams);

        // The tab: a touch area a little wider than the visible strip, so it is easy to hit
        // without covering more of the game than a few millimetres.
        tab = new FrameLayout(activity);
        tabStrip = new View(activity);
        GradientDrawable stripBackground = new GradientDrawable();
        stripBackground.setColor(0xB36366F1);
        stripBackground.setCornerRadius(dp(4));
        tabStrip.setBackground(stripBackground);
        stripParams = new FrameLayout.LayoutParams(dp(TAB_STRIP_WIDTH_DP), dp(TAB_HEIGHT_DP));
        tab.addView(tabStrip, stripParams);
        tabParams = new RelativeLayout.LayoutParams(dp(TAB_TOUCH_WIDTH_DP), dp(TAB_HEIGHT_DP));
        tabParams.topMargin = preferences.getInt(KEY_TAB_Y, dp(100));
        tab.setVisibility(View.GONE);
        parent.addView(tab, tabParams);
        placeTabSide();

        root.post(() -> {
            int margin = dp(12);
            int maxX = Math.max(margin, parent.getWidth() - root.getWidth() - margin);
            int maxY = Math.max(margin, parent.getHeight() - toggleButton.getHeight() - margin);

            float x = Math.max(margin, Math.min(maxX, root.getX()));
            root.setX(x);

            rootParams.topMargin = Math.max(margin, Math.min(maxY, rootParams.topMargin));
            root.setLayoutParams(rootParams);

            tabParams.topMargin = clampTabY(tabParams.topMargin);
            tab.setLayoutParams(tabParams);

            preferences.edit()
                    .putInt(KEY_X, Math.round(x))
                    .putInt(KEY_Y, rootParams.topMargin)
                    .apply();
        });

        toggleButton.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = event.getRawX();
                    downRawY = event.getRawY();
                    startX = Math.round(root.getX());
                    startY = rootParams.topMargin;
                    dragging = false;
                    longPressFired = false;
                    wakeUp();
                    handler.postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout());
                    return true;

                case MotionEvent.ACTION_MOVE:
                    if (longPressFired) {
                        return true;
                    }
                    float dx = event.getRawX() - downRawX;
                    float dy = event.getRawY() - downRawY;

                    if (!dragging && (Math.abs(dx) > touchSlop ||
                            Math.abs(dy) > touchSlop)) {
                        dragging = true;
                        handler.removeCallbacks(longPressRunnable);
                    }

                    if (dragging) {
                        int margin = dp(12);
                        int maxX = Math.max(margin, parent.getWidth() - root.getWidth() - margin);
                        int maxY = Math.max(margin, parent.getHeight() - toggleButton.getHeight() - margin);

                        float newX = Math.max(margin, Math.min(maxX, startX + dx));
                        root.setX(newX);

                        rootParams.topMargin = Math.round(
                                Math.max(margin, Math.min(maxY, startY + dy)));

                        root.setLayoutParams(rootParams);
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                    handler.removeCallbacks(longPressRunnable);
                    if (longPressFired) {
                        return true;
                    }
                    if (dragging) {
                        preferences.edit()
                                .putInt(KEY_X, Math.round(root.getX()))
                                .putInt(KEY_Y, rootParams.topMargin)
                                .apply();
                    } else {
                        setMenuOpen(!menuOpen);
                    }
                    scheduleFade();
                    return true;

                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(longPressRunnable);
                    scheduleFade();
                    return true;
            }
            return true;
        });

        tab.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    tabDownRawX = event.getRawX();
                    tabDownRawY = event.getRawY();
                    tabStartY = tabParams.topMargin;
                    tabDragging = false;
                    return true;

                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - tabDownRawX;
                    float dy = event.getRawY() - tabDownRawY;
                    if (!tabDragging && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                        tabDragging = true;
                    }
                    if (tabDragging) {
                        tabParams.topMargin = clampTabY(Math.round(tabStartY + dy));
                        // Dragged across the middle of the screen: move to that edge.
                        int[] origin = new int[2];
                        parent.getLocationOnScreen(origin);
                        boolean right = event.getRawX() - origin[0] > parent.getWidth() / 2f;
                        if (right != tabOnRight) {
                            tabOnRight = right;
                            placeTabSide();
                        }
                        tab.setLayoutParams(tabParams);
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                    if (tabDragging) {
                        preferences.edit()
                                .putInt(KEY_TAB_Y, tabParams.topMargin)
                                .putBoolean(KEY_TAB_RIGHT, tabOnRight)
                                .apply();
                    } else {
                        show();
                    }
                    return true;

                case MotionEvent.ACTION_CANCEL:
                    return true;
            }
            return true;
        });

        applyVisibility();
        scheduleFade();
    }

    /** The engine's visibility: false in multiplayer games, where cheats are refused anyway. */
    void setVisible(boolean visible) {
        engineVisible = visible;
        applyVisibility();
    }

    /** Hide the button and its menu behind the edge tab. */
    void hide() {
        handler.removeCallbacks(longPressRunnable);
        setMenuOpen(false);

        // The tab goes to the edge nearest the button, at the button's height.
        float centerX = root.getX() + toggleButton.getLeft() + toggleButton.getWidth() / 2f;
        tabOnRight = centerX > parent.getWidth() / 2f;
        placeTabSide();
        tabParams.topMargin = clampTabY(rootParams.topMargin
                + toggleButton.getHeight() / 2 - dp(TAB_HEIGHT_DP) / 2);
        tab.setLayoutParams(tabParams);

        userHidden = true;
        preferences.edit()
                .putBoolean(KEY_HIDDEN, true)
                .putBoolean(KEY_TAB_RIGHT, tabOnRight)
                .putInt(KEY_TAB_Y, tabParams.topMargin)
                .apply();
        applyVisibility();
    }

    /** Bring the button back where it was. */
    void show() {
        userHidden = false;
        preferences.edit().putBoolean(KEY_HIDDEN, false).apply();
        applyVisibility();
        wakeUp();
        scheduleFade();
    }

    private void applyVisibility() {
        boolean showButton = engineVisible && !userHidden;
        boolean showTab = engineVisible && userHidden;
        if (!showButton) {
            setMenuOpen(false);
        }
        root.setVisibility(showButton ? View.VISIBLE : View.GONE);
        tab.setVisibility(showTab ? View.VISIBLE : View.GONE);
        if (showTab) {
            tab.bringToFront();
        }
    }

    private void setMenuOpen(boolean open) {
        boolean changed = open != menuOpen;
        menuOpen = open;
        toggleButton.setBackground(buttonBackground(open));
        toggleButton.setText(open ? "✕" : "GX");
        if (open) {
            scroll.setVisibility(View.VISIBLE);
            if (changed) {
                requestPlayers();
                scroll.setAlpha(0f);
                scroll.setTranslationY(-dp(8));
                scroll.animate().alpha(1f).translationY(0f).setDuration(160).start();
            }
        } else {
            scroll.animate().cancel();
            scroll.setVisibility(View.GONE);
        }
        if (open) {
            wakeUp();
        } else {
            scheduleFade();
        }
    }

    /** Full opacity now; fades again after a while left alone. */
    private void wakeUp() {
        handler.removeCallbacks(fadeRunnable);
        root.animate().cancel();
        root.setAlpha(1f);
    }

    private void scheduleFade() {
        handler.removeCallbacks(fadeRunnable);
        handler.postDelayed(fadeRunnable, FADE_DELAY_MS);
    }

    private void placeTabSide() {
        tabParams.removeRule(RelativeLayout.ALIGN_PARENT_LEFT);
        tabParams.removeRule(RelativeLayout.ALIGN_PARENT_RIGHT);
        tabParams.addRule(tabOnRight ? RelativeLayout.ALIGN_PARENT_RIGHT
                : RelativeLayout.ALIGN_PARENT_LEFT);
        stripParams.gravity = (tabOnRight ? Gravity.END : Gravity.START) | Gravity.CENTER_VERTICAL;
        tabStrip.setLayoutParams(stripParams);
    }

    private int clampTabY(int y) {
        int margin = dp(8);
        int max = Math.max(margin, parent.getHeight() - dp(TAB_HEIGHT_DP) - margin);
        if (parent.getHeight() <= 0) {
            return Math.max(margin, y);
        }
        return Math.max(margin, Math.min(max, y));
    }

    // ---------------------------------------------------------------------------------------
    // Diplomacy list

    private void requestPlayers() {
        if (activity instanceof GeneralsZHActivity) {
            ((GeneralsZHActivity) activity).sendCheatOverlayCommand(PLAYERS_REQUEST);
        }
    }

    /**
     * The engine's answer to {@link #requestPlayers}, one record per line:
     * "P TAB index TAB colour(ARGB hex) TAB local(1/0) TAB name" for each side, then
     * "R TAB a TAB b TAB relationship of a towards b (0 enemy, 1 neutral, 2 ally)".
     */
    void updatePlayers(String payload) {
        if (playersBox == null) {
            return;
        }
        sides.clear();
        relations.clear();
        betrayed.clear();
        for (String line : payload.split("\n")) {
            String[] f = line.split("\t", 5);
            try {
                if (f.length >= 5 && "P".equals(f[0])) {
                    sides.add(new Side(Integer.parseInt(f[1]),
                            (int) Long.parseLong(f[2], 16) | 0xFF000000,
                            "1".equals(f[3]), f[4]));
                } else if (f.length >= 4 && "R".equals(f[0])) {
                    int key = pairKey(Integer.parseInt(f[1]), Integer.parseInt(f[2]));
                    relations.put(key, Integer.parseInt(f[3]));
                    if (f.length >= 5 && "1".equals(f[4])) {
                        betrayed.add(key);
                    }
                } else if (f.length >= 2 && "L".equals(f[0])) {
                    lastManStanding = "1".equals(f[1]);
                }
            } catch (NumberFormatException ignored) {
                // a malformed line: skip it
            }
        }
        // Keep the side being looked at if it is still there, else start from the player's own.
        boolean kept = false;
        for (Side side : sides) {
            kept |= side.index == perspective;
        }
        if (!kept) {
            perspective = -1;
            for (Side side : sides) {
                if (side.local) {
                    perspective = side.index;
                }
            }
            if (perspective < 0 && !sides.isEmpty()) {
                perspective = sides.get(0).index;
            }
        }
        rebuildDiplomacy();
    }

    private static int pairKey(int a, int b) {
        return a * 16 + b;
    }

    private void rebuildDiplomacy() {
        if (sides.size() < 2) {
            showPlayersMessage("No other players", "لا يوجد لاعبون آخرون");
            return;
        }
        playersBox.removeAllViews();

        playersBox.addView(lastManStandingRow(), menuRowParams());

        // Whose relationships: one chip per side.
        TextView hint = new TextView(activity);
        hint.setText(localizedCommand("Relations of:", "علاقات:"));
        hint.setTextColor(0x99FFFFFF);
        hint.setTextSize(8);
        hint.setPadding(dp(4), 0, dp(4), dp(4));
        playersBox.addView(hint);

        android.widget.HorizontalScrollView chipScroll = new android.widget.HorizontalScrollView(activity);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout chips = new LinearLayout(activity);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        for (Side side : sides) {
            chips.addView(sideChip(side, side.index == perspective));
        }
        chipScroll.addView(chips);
        LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipParams.bottomMargin = dp(6);
        playersBox.addView(chipScroll, chipParams);

        // Towards every other side: Enemy / Ally.
        for (Side side : sides) {
            if (side.index == perspective) {
                continue;
            }
            Integer relation = relations.get(pairKey(perspective, side.index));
            playersBox.addView(playerRow(side, relation == null ? 1 : relation), menuRowParams());
        }
    }

    /** "Last side standing": an on/off row; victory then needs every other side gone, allies too. */
    private View lastManStandingRow() {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(6), dp(8), dp(6));
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(lastManStanding ? 0x26C084FC : 0x14FFFFFF);
        fill.setCornerRadius(dp(12));
        if (lastManStanding) {
            fill.setStroke(dp(1), 0x99C084FC);
        }
        row.setBackground(fill);

        TextView text = new TextView(activity);
        text.setText(localizedCommand("Last side standing", "حتى آخر لاعب"));
        text.setTextColor(0xF2FFFFFF);
        text.setTextSize(10);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // A small switch drawn by hand: a track with the knob left (off) or right (on).
        FrameLayout track = new FrameLayout(activity);
        GradientDrawable trackShape = new GradientDrawable();
        trackShape.setCornerRadius(dp(10));
        trackShape.setColor(lastManStanding ? 0xFFA855F7 : 0x33FFFFFF);
        track.setBackground(trackShape);
        View knob = new View(activity);
        GradientDrawable knobShape = new GradientDrawable();
        knobShape.setShape(GradientDrawable.OVAL);
        knobShape.setColor(Color.WHITE);
        knob.setBackground(knobShape);
        FrameLayout.LayoutParams knobParams = new FrameLayout.LayoutParams(dp(16), dp(16));
        knobParams.gravity = (lastManStanding ? Gravity.END : Gravity.START) | Gravity.CENTER_VERTICAL;
        knobParams.leftMargin = dp(2);
        knobParams.rightMargin = dp(2);
        track.addView(knob, knobParams);
        row.addView(track, new LinearLayout.LayoutParams(dp(36), dp(20)));

        row.setOnClickListener(v -> {
            wakeUp();
            lastManStanding = !lastManStanding;
            if (activity instanceof GeneralsZHActivity) {
                ((GeneralsZHActivity) activity).sendCheatOverlayCommand(
                        lastManStanding ? LAST_MAN_STANDING_ON : LAST_MAN_STANDING_OFF);
            }
            rebuildDiplomacy();
            handler.postDelayed(this::requestPlayers, 600);
        });
        return row;
    }

    private View sideChip(Side side, boolean selected) {
        LinearLayout chip = new LinearLayout(activity);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(dp(8), dp(5), dp(10), dp(5));
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(14));
        if (selected) {
            shape.setColor((side.color & 0x00FFFFFF) | 0x59000000);
            shape.setStroke(dp(1.5f), side.color);
        } else {
            shape.setColor(0x14FFFFFF);
            shape.setStroke(dp(1), 0x22FFFFFF);
        }
        chip.setBackground(shape);

        View dot = new View(activity);
        GradientDrawable dotShape = new GradientDrawable();
        dotShape.setShape(GradientDrawable.OVAL);
        dotShape.setColor(side.color);
        dot.setBackground(dotShape);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(9), dp(9));
        dotParams.rightMargin = dp(5);
        chip.addView(dot, dotParams);

        TextView label = new TextView(activity);
        label.setText(side.local ? displayName(side) + " (أنت)" : displayName(side));
        label.setTextColor(selected ? Color.WHITE : 0xCCFFFFFF);
        label.setTextSize(9);
        label.setSingleLine(true);
        label.setMaxWidth(dp(96));
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        chip.addView(label);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.rightMargin = dp(5);
        chip.setLayoutParams(params);
        chip.setOnClickListener(v -> {
            wakeUp();
            perspective = side.index;
            rebuildDiplomacy();
        });
        return chip;
    }

    private static String displayName(Side side) {
        return side.name.isEmpty() ? "Player " + side.index : side.name;
    }

    private void showPlayersMessage(String english, String arabic) {
        playersBox.removeAllViews();
        TextView note = new TextView(activity);
        note.setText(localizedCommand(english, arabic));
        note.setTextColor(0x99FFFFFF);
        note.setTextSize(9);
        note.setPadding(dp(6), dp(2), dp(6), dp(6));
        playersBox.addView(note);
    }

    /** Another side: its colour, its name, and Enemy / Ally (towards the chosen side) with the current one lit. */
    private View playerRow(Side side, int relation) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(5), dp(6), dp(5));
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(0x14FFFFFF);
        fill.setCornerRadius(dp(12));
        fill.setStroke(dp(1), (side.color & 0x00FFFFFF) | 0x55000000);
        row.setBackground(fill);

        View swatch = new View(activity);
        GradientDrawable swatchShape = new GradientDrawable();
        swatchShape.setShape(GradientDrawable.OVAL);
        swatchShape.setColor(side.color);
        swatchShape.setStroke(dp(1), 0x66FFFFFF);
        swatch.setBackground(swatchShape);
        LinearLayout.LayoutParams swatchParams = new LinearLayout.LayoutParams(dp(12), dp(12));
        swatchParams.rightMargin = dp(8);
        row.addView(swatch, swatchParams);

        TextView label = new TextView(activity);
        label.setText(side.local ? displayName(side) + " (أنت)" : displayName(side));
        label.setTextColor(side.color);
        label.setTextSize(10);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final boolean locked = betrayed.contains(pairKey(perspective, side.index));
        final TextView enemy = relationButton("Enemy", "عدو", 0xFFEF4444, relation == ENEMIES);
        final TextView ally = locked
                ? relationButton("Betrayed", "خيانة", 0xFF64748B, false)
                : relationButton("Ally", "حليف", 0xFF22C55E, relation == ALLIES);
        LinearLayout.LayoutParams enemyParams = new LinearLayout.LayoutParams(dp(46), dp(32));
        enemyParams.leftMargin = dp(6);
        LinearLayout.LayoutParams allyParams = new LinearLayout.LayoutParams(dp(46), dp(32));
        allyParams.leftMargin = dp(4);
        row.addView(enemy, enemyParams);
        row.addView(ally, allyParams);

        final int a = perspective;
        final int b = side.index;
        enemy.setOnClickListener(v -> setRelation(a, b, false, enemy, ally));
        if (locked) {
            // A betrayal is final (the engine refuses it too): the Ally button stays dead.
            ally.setAlpha(0.6f);
        } else {
            ally.setOnClickListener(v -> setRelation(a, b, true, enemy, ally));
        }
        return row;
    }

    private void setRelation(int a, int b, boolean toAlly, TextView enemy, TextView ally) {
        wakeUp();
        styleRelationButton(enemy, 0xFFEF4444, !toAlly);
        styleRelationButton(ally, 0xFF22C55E, toAlly);
        int value = toAlly ? ALLIES : ENEMIES;
        relations.put(pairKey(a, b), value);
        relations.put(pairKey(b, a), value);
        if (activity instanceof GeneralsZHActivity) {
            ((GeneralsZHActivity) activity).sendCheatOverlayCommand(
                    DIPLOMACY_BASE + (a * 16 + b) * 2 + (toAlly ? 1 : 0));
        }
        // The change lands in the game a frame or two later: read the matrix back then.
        handler.postDelayed(this::requestPlayers, 600);
    }

    private TextView relationButton(String english, String arabic, int accent, boolean selected) {
        TextView button = new TextView(activity);
        button.setGravity(Gravity.CENTER);
        button.setTextSize(8);
        button.setText(localizedCommand(english, arabic));
        button.setClickable(true);
        styleRelationButton(button, accent, selected);
        return button;
    }

    private void styleRelationButton(TextView button, int accent, boolean selected) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(10));
        if (selected) {
            shape.setColor((accent & 0x00FFFFFF) | 0xD9000000);
            button.setTextColor(Color.WHITE);
        } else {
            shape.setColor(0x10FFFFFF);
            shape.setStroke(dp(1), (accent & 0x00FFFFFF) | 0x66000000);
            button.setTextColor(0xCCFFFFFF);
        }
        button.setBackground(shape);
    }

    /** The round button's face: a blue gradient, or a warmer one while the menu is open. */
    private GradientDrawable buttonBackground(boolean open) {
        GradientDrawable face = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                open ? new int[] { 0xFFF97316, 0xFFDB2777 } : new int[] { 0xFF3B82F6, 0xFF6366F1 });
        face.setShape(GradientDrawable.OVAL);
        face.setStroke(dp(1.5f), 0x66FFFFFF);
        return face;
    }

    /**
     * A section's header: its name in the section colour and a chevron. A tap folds or unfolds
     * {@code body}; whether each section is open is kept in the preferences (closed by default).
     */
    private View sectionHeader(String english, String arabic, int accent, View body) {
        final String prefKey = "section_open_" + english;
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), dp(7), dp(8), dp(7));
        header.setClickable(true);

        GradientDrawable fill = new GradientDrawable();
        fill.setColor((accent & 0x00FFFFFF) | 0x14000000);
        fill.setCornerRadius(dp(10));
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(10));
        header.setBackground(new RippleDrawable(
                ColorStateList.valueOf((accent & 0x00FFFFFF) | 0x44000000), fill, mask));

        TextView label = new TextView(activity);
        label.setText(english + "  ·  " + arabic);
        label.setTextColor(accent);
        label.setTextSize(9);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        label.setLetterSpacing(0.08f);
        header.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView chevron = new TextView(activity);
        chevron.setText("▾");
        chevron.setTextColor(accent);
        chevron.setTextSize(12);
        header.addView(chevron);

        boolean open = preferences.getBoolean(prefKey, false);
        body.setVisibility(open ? View.VISIBLE : View.GONE);
        chevron.setRotation(open ? 0f : -90f);

        header.setOnClickListener(v -> {
            wakeUp();
            boolean nowOpen = body.getVisibility() != View.VISIBLE;
            body.setVisibility(nowOpen ? View.VISIBLE : View.GONE);
            chevron.animate().rotation(nowOpen ? 0f : -90f).setDuration(150).start();
            preferences.edit().putBoolean(prefKey, nowOpen).apply();
            if (nowOpen && body.findViewWithTag("players") != null) {
                requestPlayers();
            }
        });

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(4);
        params.bottomMargin = dp(4);
        header.setLayoutParams(params);
        return header;
    }

    /** One command: a rounded row with a coloured dot, the English name and the Arabic one below. */
    private View menuRow(String english, String arabic, int accent) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(6), dp(10), dp(6));
        row.setClickable(true);
        row.setFocusable(true);

        GradientDrawable fill = new GradientDrawable();
        fill.setColor(0x14FFFFFF);
        fill.setCornerRadius(dp(12));
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(12));
        row.setBackground(new RippleDrawable(
                ColorStateList.valueOf((accent & 0x00FFFFFF) | 0x55000000), fill, mask));

        View dot = new View(activity);
        GradientDrawable dotShape = new GradientDrawable();
        dotShape.setShape(GradientDrawable.OVAL);
        dotShape.setColor(accent);
        dot.setBackground(dotShape);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(7), dp(7));
        dotParams.rightMargin = dp(10);
        row.addView(dot, dotParams);

        TextView text = new TextView(activity);
        text.setText(localizedCommand(english, arabic));
        text.setTextColor(0xF2FFFFFF);
        text.setTextSize(10);
        text.setLineSpacing(0, 1.05f);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private LinearLayout.LayoutParams menuRowParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(4);
        return params;
    }

    private CharSequence localizedCommand(String english, String arabic) {
        String text = english + "\n" + arabic;
        SpannableString styled = new SpannableString(text);
        int arabicStart = english.length() + 1;
        styled.setSpan(new RelativeSizeSpan(0.88f), arabicStart, text.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        styled.setSpan(new ForegroundColorSpan(0xA6FFFFFF), arabicStart, text.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return styled;
    }

    private void sendCommand(int command) {
        wakeUp();
        if (activity instanceof GeneralsZHActivity) {
            ((GeneralsZHActivity) activity).sendCheatOverlayCommand(command);
        }
    }

    private int dp(float value) {
        return (int) (value * activity.getResources()
                .getDisplayMetrics().density + 0.5f);
    }
}
