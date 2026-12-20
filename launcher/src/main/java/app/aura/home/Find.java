package app.aura.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Universal on-device Spotlight: one frosted pill at the top and, under it, matching apps in your
 * tile look plus secondary matches across Continue Watching, saved Watchlist titles, inputs,
 * settings, and quick actions. A name's start counts most, then a word's start ("pr" finds Amazon
 * Prime Video), then its initials ("yk" finds YouTube Kids), then anywhere in it, then an ordered
 * subsequence ("ntflx" finds Netflix). OK on the keyboard opens the best match; Down reaches every
 * row; the last row searches the whole TV for what you typed.
 */
final class Find extends FrameLayout {
    static final class QuickItem {
        final int icon;
        final String title, tag, keywords;
        final Runnable run;

        QuickItem(int icon, String title, String tag, String keywords, Runnable run) {
            this.icon = icon;
            this.title = title == null ? "" : title;
            this.tag = tag == null ? "" : tag;
            this.keywords = keywords == null ? "" : keywords;
            this.run = run;
        }
    }

    interface Host {
        void dismiss();

        /** Every app that can be found (hidden ones too, except in a kids' profile). */
        List<AppRepo.App> apps();

        /** The apps to offer before anything is typed: the first on the grid. */
        List<AppRepo.App> suggested();

        Tiles.Painter art(AppRepo.App a);

        boolean glass();

        Backdrop backdrop();

        void open(AppRepo.App a, View from);

        default void hold(AppRepo.App a, Card from) {
        }

        /** The TV's own search, for what isn't an app. */
        void everywhere(String text);

        default List<Continue.Item> continueItems() {
            return Collections.emptyList();
        }

        default List<Picks.Pick> savedWatch() {
            return Collections.emptyList();
        }

        default List<QuickItem> quickItems() {
            return Collections.emptyList();
        }

        default void openContinue(Continue.Item item, View from) {
        }

        default void openWatch(Picks.Pick pick, View from) {
        }
    }

    private interface ViewAction {
        void run(View from);
    }

    private static final class Match {
        final int score, kindOrder, icon;
        final String title, tag;
        final ViewAction run;

        Match(int score, int kindOrder, int icon, String title, String tag, ViewAction run) {
            this.score = score;
            this.kindOrder = kindOrder;
            this.icon = icon;
            this.title = title;
            this.tag = tag;
            this.run = run;
        }
    }

    private static final int MAX = 5, W = 148, H = 84;

    private final Host host;
    private EditText field;
    private Pad clearBtn;
    private HorizontalScrollView recentScroll, moreScroll;
    private LinearLayout recentRow, moreRow;
    private LinearLayout results;
    private TextView recentLabel, label, moreLabel, everywhere;
    private View everywhereRow;
    private List<AppRepo.App> cachedApps = Collections.emptyList();
    private SearchName[] cachedFolded = new SearchName[0];
    private boolean shown;
    /** The best app match on show, for OK on the keyboard. */
    private AppRepo.App first;
    /** The best Spotlight secondary match on show when no app matched. */
    private Runnable firstAction;

    Find(Context c, Host h) {
        super(c);
        host = h;
        setVisibility(GONE);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        setClipChildren(false);
    }

    private void buildContent(Context c, Host h) {
        GlassFrame veil = new GlassFrame(c, h.backdrop(), 0, 0.62f);
        veil.edgeLight = false;
        veil.setOnClickListener(v -> host.dismiss());
        veil.setFocusable(false);
        addView(veil, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setClipChildren(false);

        // the pill: a glass bar, the glass icon, the words as they're typed, and a compact clear control
        final Paint pillBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
        pillBorder.setStyle(Paint.Style.STROKE);
        pillBorder.setStrokeWidth(Ui.dpf(1.5f));
        pillBorder.setColor(0xE6FFFFFF);
        final RectF pillRect = new RectF();
        final GlassFrame pill = new GlassFrame(c, h.backdrop(), 24, 0.35f) {
            @Override
            protected void dispatchDraw(Canvas canvas) {
                super.dispatchDraw(canvas);
                if (field.hasFocus()) {
                    float half = pillBorder.getStrokeWidth() / 2f;
                    pillRect.set(half, half, getWidth() - half, getHeight() - half);
                    float r = Math.max(0f, radius - half);
                    canvas.drawRoundRect(pillRect, r, r, pillBorder);
                }
            }
        };
        pill.frost = 0.08f;
        pill.setClickable(true);
        pill.setFocusable(false);
        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(18), 0, Ui.dp(12), 0);
        ImageView glass = new ImageView(c);
        glass.setImageResource(R.drawable.ic_search);
        glass.setColorFilter(0xCCFFFFFF);
        bar.addView(glass, new LinearLayout.LayoutParams(Ui.dp(20), Ui.dp(20)));
        field = new EditText(c);
        field.setId(View.generateViewId());
        field.setSingleLine(true);
        field.setBackground(null);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImeOptions(EditorInfo.IME_ACTION_GO);
        field.setHint(getContext().getString(R.string.find_placeholder));
        field.setTextColor(0xFFFFFFFF);
        field.setHintTextColor(0x73FFFFFF);
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f * Ui.textScale);
        field.setTypeface(Ui.semibold);
        field.setPadding(Ui.dp(14), 0, 0, 0);
        field.setOnFocusChangeListener((v, has) -> pill.invalidate());
        field.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int n) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int n) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (shown) fill(s.toString());
            }
        });
        field.setOnEditorActionListener((v, id, e) -> {
            if (e != null && e.getAction() != KeyEvent.ACTION_DOWN) return true;
            String raw = field.getText().toString().trim();
            // Go: best app match, else best Spotlight match, else TV-wide search
            if (first != null && results.getChildCount() > 0) {
                recordRecent(getContext(), raw);
                host.open(first, ((ViewGroup) results.getChildAt(0)).getChildAt(0));
            } else if (firstAction != null) {
                firstAction.run();
            } else if (!raw.isEmpty() && !Profiles.kids(getContext())) {
                recordRecent(getContext(), raw);
                host.everywhere(raw);
            }
            return true;
        });
        bar.addView(field, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        clearBtn = new Pad(c, null, 14, 0f);
        clearBtn.setId(View.generateViewId());
        clearBtn.plainColor = 0x1FFFFFFF;
        clearBtn.edgeLight = false;
        clearBtn.focusScale = 1.08f;
        clearBtn.setVisibility(GONE);
        clearBtn.setContentDescription(c.getString(R.string.find_clear_recents));
        TextView xText = clearBtn.tint(Ui.text(c, 16, Ui.semibold, 0xFFFFFFFF), 0.9f);
        xText.setText("\u00D7");
        xText.setGravity(Gravity.CENTER);
        clearBtn.addView(xText, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        clearBtn.onClick = () -> {
            field.setText("");
            field.requestFocus();
        };
        LinearLayout.LayoutParams cbl = new LinearLayout.LayoutParams(Ui.dp(28), Ui.dp(28));
        cbl.leftMargin = Ui.dp(8);
        bar.addView(clearBtn, cbl);

        pill.addView(bar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        col.addView(pill, new LinearLayout.LayoutParams(Ui.dp(Ui.clampW(560)), Ui.dp(48)));

        // recent search pills (shown only when the search bar is empty and recents exist)
        recentLabel = Ui.caps(c, 7.5f, 0x8CFFFFFF, 0.28f);
        recentLabel.setText(getContext().getString(R.string.find_recent));
        recentLabel.setVisibility(GONE);
        LinearLayout.LayoutParams rcl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rcl.topMargin = Ui.dp(12);
        col.addView(recentLabel, rcl);

        recentScroll = new HorizontalScrollView(c);
        recentScroll.setHorizontalScrollBarEnabled(false);
        recentScroll.setHorizontalFadingEdgeEnabled(true);
        recentScroll.setFadingEdgeLength(Ui.dp(24));
        recentScroll.setClipChildren(false);
        recentScroll.setClipToPadding(false);
        recentScroll.setFocusable(false);
        recentScroll.setPadding(Ui.dp(12), Ui.dp(4), Ui.dp(12), Ui.dp(4));
        recentScroll.setVisibility(GONE);
        recentRow = new LinearLayout(c);
        recentRow.setOrientation(LinearLayout.HORIZONTAL);
        recentRow.setGravity(Gravity.CENTER_VERTICAL);
        recentRow.setClipChildren(false);
        recentRow.setClipToPadding(false);
        recentRow.setVisibility(GONE);
        recentScroll.addView(recentRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams rrl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rrl.topMargin = Ui.dp(6);
        col.addView(recentScroll, rrl);

        label = Ui.caps(c, 7.5f, 0x8CFFFFFF, 0.28f);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ll.topMargin = Ui.dp(12);
        col.addView(label, ll);

        results = new LinearLayout(c);
        results.setClipChildren(false);
        results.setClipToPadding(false);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rl.topMargin = Ui.dp(10);
        col.addView(results, rl);

        // unified Spotlight secondary matches: Continue Watching, Watchlist, inputs, settings, quick actions
        moreLabel = Ui.caps(c, 7.5f, 0x8CFFFFFF, 0.28f);
        moreLabel.setText(getContext().getString(R.string.find_more));
        moreLabel.setVisibility(GONE);
        LinearLayout.LayoutParams mll = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mll.topMargin = Ui.dp(12);
        col.addView(moreLabel, mll);

        moreScroll = new HorizontalScrollView(c);
        moreScroll.setHorizontalScrollBarEnabled(false);
        moreScroll.setHorizontalFadingEdgeEnabled(true);
        moreScroll.setFadingEdgeLength(Ui.dp(24));
        moreScroll.setClipChildren(false);
        moreScroll.setClipToPadding(false);
        moreScroll.setFocusable(false);
        moreScroll.setPadding(Ui.dp(12), Ui.dp(4), Ui.dp(12), Ui.dp(4));
        moreScroll.setVisibility(GONE);
        moreRow = new LinearLayout(c);
        moreRow.setOrientation(LinearLayout.HORIZONTAL);
        moreRow.setGravity(Gravity.CENTER_VERTICAL);
        moreRow.setClipChildren(false);
        moreRow.setClipToPadding(false);
        moreRow.setVisibility(GONE);
        moreScroll.addView(moreRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams mrl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mrl.topMargin = Ui.dp(6);
        col.addView(moreScroll, mrl);

        // the TV's own search, for a film or a song rather than an app
        Pad row = new Pad(c, null, 18, 0f);
        row.row = true;
        row.plainColor = 0x14FFFFFF;
        row.edgeLight = false;
        row.focusScale = 1.04f;
        everywhere = row.tint(Ui.text(c, 13.5f, Ui.medium, 0xFFFFFFFF), 0.85f);
        everywhere.setGravity(Gravity.CENTER);
        row.addView(everywhere, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        row.onClick = () -> {
            String raw = field.getText().toString().trim();
            recordRecent(getContext(), raw);
            host.everywhere(raw);
        };
        row.setId(View.generateViewId());
        everywhereRow = row;
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(Ui.dp(Ui.clampW(360)), Ui.dp(38));
        el.topMargin = Ui.dp(14);
        col.addView(row, el);

        LayoutParams cl = new LayoutParams(Ui.dp(Ui.clampW(860)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        cl.topMargin = Ui.dp(24);
        addView(col, cl);
    }

    boolean isOpen() {
        return shown;
    }

    /** Text sent from the phone while Find is open: replaces what's in the pill. */
    void type(String typed) {
        if (!shown) return;
        field.setText(typed);
        field.setSelection(field.length());
    }

    @Override
    public boolean hasOverlappingRendering() {
        return !Ui.light && super.hasOverlappingRendering();
    }

    /** Opens with {@code typed} already in the field (a letter pressed on the home screen), the keyboard up. */
    void open(String typed) {
        if (field == null) buildContent(getContext(), host);
        shown = false;
        cacheApps();
        field.setText(typed);
        field.setSelection(field.length());
        shown = true;
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
        setVisibility(VISIBLE);
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f * Ui.textScale);
        boolean calm = Ui.calm();
        animate().cancel();
        setAlpha(0f);
        animate().alpha(1f).setDuration(calm ? Ui.LOW_FOCUS_IN : 240).setStartDelay(0)
                .setInterpolator(calm ? Ui.EASE_DECEL : Ui.SOFT).withEndAction(null).start();
        fill(typed);
        field.requestFocus();
        field.post(() -> {
            // shut again before this ran (Back at once): a keyboard now would rise over home and take the remote
            if (!shown) return;
            Compat.keyboard(field, true);
        });
    }

    /** The list of apps changed (one installed or removed): the matches made again. */
    void refresh() {
        if (shown) {
            cacheApps();
            fill(field.getText().toString());
        }
    }

    void close() {
        if (!shown) return;
        shown = false;
        first = null;
        firstAction = null;
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        Compat.keyboard(field, false);
        field.clearFocus();
        boolean calm = Ui.calm();
        animate().cancel();
        animate().alpha(0f).setDuration(calm ? Ui.CLOSE : 180).setStartDelay(0)
                .setInterpolator(calm ? Ui.EASE_STANDARD : Ui.SOFT).withEndAction(() -> {
            if (shown) return;
            setVisibility(GONE);
            recentRow.removeAllViews();
            recentScroll.setVisibility(GONE);
            clearResults();
            moreRow.removeAllViews();
            moreScroll.setVisibility(GONE);
            cachedApps = Collections.emptyList();
            cachedFolded = new SearchName[0];
        }).start();
    }

    private void cacheApps() {
        List<AppRepo.App> list = host.apps();
        if (list == null || list.isEmpty()) {
            cachedApps = Collections.emptyList();
            cachedFolded = new SearchName[0];
            return;
        }
        int n = list.size();
        cachedApps = new ArrayList<>(list);
        cachedFolded = new SearchName[n];
        for (int i = 0; i < n; i++) {
            AppRepo.App a = cachedApps.get(i);
            cachedFolded[i] = new SearchName(a != null ? fold(a.label) : "");
        }
    }

    private void clearResults() {
        for (int i = 0; i < results.getChildCount(); i++) {
            View child = results.getChildAt(i);
            if (child instanceof ViewGroup && ((ViewGroup) child).getChildCount() > 0) {
                View firstChild = ((ViewGroup) child).getChildAt(0);
                if (firstChild instanceof Card) ((Card) firstChild).release();
            }
        }
        results.removeAllViews();
    }

    /** The matches for {@code q}, best first; before anything is typed, recents and suggestions. */
    private void fill(String q) {
        boolean hasText = field.length() > 0;
        if (!hasText && clearBtn.hasFocus()) field.requestFocus();
        clearBtn.setVisibility(hasText ? VISIBLE : GONE);

        String raw = q == null ? "" : q.trim();
        String query = fold(raw);
        boolean kids = Profiles.kids(getContext());

        // 1. Recent search pills (empty query only)
        recentRow.removeAllViews();
        List<View> recentViews = new ArrayList<>();
        if (query.isEmpty()) {
            List<String> rec = recents(getContext());
            if (!rec.isEmpty()) {
                for (String item : rec) {
                    Pad p = makeRecentPill(item, false);
                    p.onClick = () -> {
                        type(item);
                        field.requestFocus();
                    };
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (recentRow.getChildCount() > 0) lp.leftMargin = Ui.dp(10);
                    recentRow.addView(p, lp);
                    recentViews.add(p);
                }
                Pad clear = makeRecentPill(getContext().getString(R.string.find_clear_recents), true);
                clear.onClick = () -> {
                    clearRecents(getContext());
                    fill("");
                    field.requestFocus();
                };
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.leftMargin = Ui.dp(10);
                recentRow.addView(clear, clp);
                recentViews.add(clear);
            }
        }
        boolean hasRecents = !recentViews.isEmpty();
        recentLabel.setVisibility(hasRecents ? VISIBLE : GONE);
        recentRow.setVisibility(hasRecents ? VISIBLE : GONE);
        recentScroll.setVisibility(hasRecents ? VISIBLE : GONE);
        if (hasRecents) recentScroll.scrollTo(0, 0);

        // 2. App matches (or Suggested apps when empty)
        List<AppRepo.App> found = new ArrayList<>();
        if (query.isEmpty()) {
            for (AppRepo.App a : host.suggested()) if (found.size() < MAX) found.add(a);
        } else {
            List<Object[]> scored = new ArrayList<>();
            for (int i = 0; i < cachedApps.size(); i++) {
                AppRepo.App a = cachedApps.get(i);
                if (a == null) continue;
                int s = cachedFolded[i].match(query);
                if (s >= 0) scored.add(new Object[]{s, a});
            }
            Collections.sort(scored, (x, y) -> (int) x[0] != (int) y[0] ? (int) x[0] - (int) y[0]
                    : ((AppRepo.App) x[1]).label.compareToIgnoreCase(((AppRepo.App) y[1]).label));
            for (Object[] s : scored) if (found.size() < MAX) found.add((AppRepo.App) s[1]);
        }

        // 3. Secondary Spotlight matches (non-empty query only)
        moreRow.removeAllViews();
        firstAction = null;
        List<View> moreViews = new ArrayList<>();
        if (!query.isEmpty()) {
            List<Match> more = collectMore(query, kids);
            for (Match m : more) {
                Pad p = makeMorePill(m, raw);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (moreRow.getChildCount() > 0) lp.leftMargin = Ui.dp(12);
                moreRow.addView(p, lp);
                moreViews.add(p);
                if (firstAction == null) {
                    final Pad target = p;
                    final Match chosen = m;
                    firstAction = () -> {
                        recordRecent(getContext(), raw);
                        chosen.run.run(target);
                    };
                }
            }
        }
        boolean hasMore = !moreViews.isEmpty();
        moreLabel.setVisibility(hasMore ? VISIBLE : GONE);
        moreRow.setVisibility(hasMore ? VISIBLE : GONE);
        moreScroll.setVisibility(hasMore ? VISIBLE : GONE);
        if (hasMore) moreScroll.scrollTo(0, 0);

        // 4. App cards row + header label
        clearResults();
        first = found.isEmpty() ? null : found.get(0);
        List<View> resultCards = new ArrayList<>();
        if (query.isEmpty()) {
            label.setText(getContext().getString(R.string.suggested));
            label.setVisibility(VISIBLE);
            results.setVisibility(VISIBLE);
        } else if (found.isEmpty() && hasMore) {
            label.setVisibility(GONE);
            results.setVisibility(GONE);
        } else {
            label.setVisibility(VISIBLE);
            label.setText(found.isEmpty() ? getContext().getString(R.string.no_app_by_that_name)
                    : getContext().getResources().getQuantityString(R.plurals.n_apps_caps, found.size(), found.size()));
            results.setVisibility(found.isEmpty() ? GONE : VISIBLE);
        }

        Context ctx = getContext();
        boolean glassStyle = host.glass();
        Backdrop bg = host.backdrop();
        boolean tvos = Prefs.tvos(ctx) || Prefs.tileStyle(ctx).equals("tvos");
        boolean sway = !Ui.calm();
        for (AppRepo.App a : found) {
            LinearLayout item = new LinearLayout(ctx);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setClipChildren(false);
            Card card = new Card(ctx, host.art(a), a.color, 14);
            card.setContentDescription(a.label);
            card.setId(View.generateViewId());
            if (glassStyle && a.art == null) card.glass = bg;
            card.tvos = tvos;
            card.sway = sway;
            card.onClick = () -> {
                recordRecent(getContext(), raw);
                host.open(a, card);
            };
            card.onLongClick = () -> host.hold(a, card);
            resultCards.add(card);
            item.addView(card, new LinearLayout.LayoutParams(Ui.dp(W), Ui.dp(H)));
            TextView name = Ui.text(ctx, 12, Ui.medium, 0xD9FFFFFF);
            name.setText(a.label);
            name.setSingleLine(true);
            name.setMaxWidth(Ui.dp(W));
            name.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nl.topMargin = Ui.dp(8);
            item.addView(name, nl);
            LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (results.getChildCount() > 0) il.leftMargin = Ui.dp(22);
            results.addView(item, il);
        }

        // 5. TV-wide search row (excluded in kids' profile)
        boolean everywhereToo = !query.isEmpty() && !kids;
        everywhereRow.setVisibility(everywhereToo ? VISIBLE : GONE);
        everywhere.setText(getContext().getString(R.string.search_the_tv_for, raw));

        // 6. Wire D-pad focus links cleanly across all visible rows
        List<List<View>> rows = new ArrayList<>();
        List<View> topRow = new ArrayList<>();
        topRow.add(field);
        if (hasText) topRow.add(clearBtn);
        rows.add(topRow);
        if (!recentViews.isEmpty()) rows.add(recentViews);
        if (!resultCards.isEmpty()) rows.add(resultCards);
        if (!moreViews.isEmpty()) rows.add(moreViews);
        if (everywhereToo) rows.add(Collections.singletonList(everywhereRow));
        for (int r = 0; r < rows.size(); r++) {
            List<View> cur = rows.get(r);
            int upId = r > 0 ? rows.get(r - 1).get(0).getId() : View.NO_ID;
            int downId = r + 1 < rows.size() ? rows.get(r + 1).get(0).getId() : View.NO_ID;
            for (int i = 0; i < cur.size(); i++) {
                View v = cur.get(i);
                v.setNextFocusUpId(upId);
                v.setNextFocusDownId(downId);
                if (v == field) {
                    v.setNextFocusRightId(hasText ? clearBtn.getId() : View.NO_ID);
                    continue;
                }
                if (v == clearBtn) {
                    v.setNextFocusLeftId(field.getId());
                    v.setNextFocusRightId(clearBtn.getId());
                    continue;
                }
                if (cur.size() > 1) {
                    v.setNextFocusLeftId(i == 0 ? v.getId() : cur.get(i - 1).getId());
                    v.setNextFocusRightId(i == cur.size() - 1 ? v.getId() : cur.get(i + 1).getId());
                } else {
                    v.setNextFocusLeftId(v.getId());
                    v.setNextFocusRightId(v.getId());
                }
            }
        }
    }

    private List<Match> collectMore(String query, boolean kids) {
        List<Match> all = new ArrayList<>();
        if (!kids) {
            List<Continue.Item> cont = host.continueItems();
            if (cont != null) {
                String tag = getContext().getString(R.string.find_tag_continue);
                for (Continue.Item it : cont) {
                    if (it == null || it.title == null) continue;
                    String title = it.title.trim();
                    if (title.isEmpty()) continue;
                    int s = bestScore(query, title, it.sub);
                    if (s >= 0) {
                        final Continue.Item item = it;
                        all.add(new Match(s, 0, R.drawable.ic_play, title, tag, v -> host.openContinue(item, v)));
                    }
                }
            }
            List<Picks.Pick> saved = host.savedWatch();
            if (saved != null) {
                String tag = getContext().getString(R.string.find_tag_watch);
                for (Picks.Pick p : saved) {
                    if (p == null || p.name == null) continue;
                    String title = p.name.trim();
                    if (title.isEmpty()) continue;
                    int s = bestScore(query, title, p.line);
                    if (s >= 0) {
                        final Picks.Pick pick = p;
                        all.add(new Match(s, 1, R.drawable.ic_star, title, tag, v -> host.openWatch(pick, v)));
                    }
                }
            }
        }
        List<QuickItem> quick = host.quickItems();
        if (quick != null) {
            for (QuickItem qi : quick) {
                if (qi == null || qi.run == null) continue;
                String title = qi.title.trim();
                if (title.isEmpty()) continue;
                int s = bestScore(query, title, qi.keywords, qi.tag);
                if (s >= 0) {
                    final QuickItem item = qi;
                    all.add(new Match(s, 2, qi.icon, title, qi.tag, v -> item.run.run()));
                }
            }
        }
        Collections.sort(all, (a, b) -> {
            if (a.score != b.score) return a.score - b.score;
            if (a.kindOrder != b.kindOrder) return a.kindOrder - b.kindOrder;
            return a.title.compareToIgnoreCase(b.title);
        });
        List<Match> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Match m : all) {
            if (out.size() >= MAX) break;
            if (seen.add(fold(m.title) + "|" + fold(m.tag))) out.add(m);
        }
        return out;
    }

    private static int bestScore(String query, String primary, String... extras) {
        int best = score(fold(primary), query);
        if (best == 0) return 0;
        for (String extra : extras) {
            if (extra == null || extra.isEmpty()) continue;
            int s = score(fold(extra), query);
            // Loose subsequences of long keyword lists are noise ("atlas" matched settings).
            if (s >= 0 && s < 4) {
                int ranked = s == 0 ? 1 : s;
                if (best < 0 || ranked < best) best = ranked;
            }
        }
        return best;
    }

    private Pad makeRecentPill(String text, boolean subtle) {
        Context c = getContext();
        Pad p = new Pad(c, null, 16, 0f);
        p.setId(View.generateViewId());
        p.plainColor = subtle ? 0x10FFFFFF : 0x1AFFFFFF;
        p.edgeLight = !subtle;
        p.edgeStrength = 0.7f;
        p.focusScale = 1.05f;
        TextView tv = p.tint(Ui.text(c, 12.5f, Ui.medium, 0xFFFFFFFF), subtle ? 0.68f : 0.9f);
        tv.setText(text);
        tv.setSingleLine(true);
        tv.setMaxWidth(Ui.dp(150));
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setPadding(Ui.dp(14), Ui.dp(7), Ui.dp(14), Ui.dp(7));
        p.addView(tv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        p.setContentDescription(text);
        return p;
    }

    private Pad makeMorePill(Match m, String rawQuery) {
        Context c = getContext();
        Pad p = new Pad(c, null, 16, 0f);
        p.setId(View.generateViewId());
        p.plainColor = 0x1CFFFFFF;
        p.edgeLight = true;
        p.edgeStrength = 0.85f;
        p.focusScale = 1.05f;
        LinearLayout inner = new LinearLayout(c);
        inner.setOrientation(LinearLayout.HORIZONTAL);
        inner.setGravity(Gravity.CENTER_VERTICAL);
        inner.setPadding(Ui.dp(14), Ui.dp(8), Ui.dp(16), Ui.dp(8));
        if (m.icon != 0) {
            ImageView iv = new ImageView(c);
            iv.setImageResource(m.icon);
            p.tint(iv, 0.9f);
            LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(Ui.dp(18), Ui.dp(18));
            il.rightMargin = Ui.dp(10);
            inner.addView(iv, il);
        }
        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView title = p.tint(Ui.text(c, 13f, Ui.semibold, 0xFFFFFFFF), 0.95f);
        title.setText(m.title);
        title.setSingleLine(true);
        title.setMaxWidth(Ui.dp(148));
        title.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (m.tag != null && !m.tag.isEmpty()) {
            TextView tag = p.tint(Ui.text(c, 10f, Ui.medium, 0xFFFFFFFF), 0.62f);
            tag.setText(m.tag);
            tag.setSingleLine(true);
            tag.setMaxWidth(Ui.dp(148));
            tag.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tl.topMargin = Ui.dp(2);
            texts.addView(tag, tl);
        }
        inner.addView(texts, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        p.addView(inner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        p.setContentDescription(m.tag == null || m.tag.isEmpty() ? m.title : m.title + ", " + m.tag);
        p.onClick = () -> {
            recordRecent(getContext(), rawQuery);
            m.run.run(p);
        };
        return p;
    }

    static List<String> recents(Context c) {
        List<String> out = new ArrayList<>();
        String raw = Prefs.of(c).getString(Prefs.FIND_RECENTS, "");
        if (raw == null || raw.isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length() && out.size() < MAX; i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty() && !out.contains(s)) out.add(s);
            }
        } catch (JSONException ignored) {
            for (String s : raw.split("\\|")) {
                String t = s.trim();
                if (!t.isEmpty() && !out.contains(t) && out.size() < MAX) out.add(t);
            }
        }
        return out;
    }

    static void recordRecent(Context c, String query) {
        if (query == null) return;
        String clean = query.trim();
        if (clean.isEmpty()) return;
        List<String> list = recents(c);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).equalsIgnoreCase(clean)) list.remove(i);
        }
        list.add(0, clean);
        while (list.size() > MAX) list.remove(list.size() - 1);
        JSONArray arr = new JSONArray();
        for (String s : list) arr.put(s);
        Prefs.of(c).edit().putString(Prefs.FIND_RECENTS, arr.toString()).apply();
    }

    static void clearRecents(Context c) {
        Prefs.of(c).edit().remove(Prefs.FIND_RECENTS).apply();
    }

    /** Lower case, accents folded: "Pokémon" is found by "pokemon". */
    private static String fold(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }

    /**
     * 0: the name starts with it; 1: a word does; 2: the initials do; 3: it's somewhere inside;
     * 4: a short shorthand starting on a word ("yt" -> YouTube, "nf" -> Netflix), or the letters in order
     * with a run of two together (a typo or abbreviation); -1: no match.
     */
    static int score(String name, String q) {
        if (name == null || q == null || q.isEmpty()) return -1;
        if (name.startsWith(q)) return 0;
        return new SearchName(name).match(q);
    }

    private static final class SearchName {
        final String label, initials;
        final String[] words;

        SearchName(String label) {
            this.label = label;
            words = BOUNDARIES.split(label);
            StringBuilder letters = new StringBuilder();
            for (String word : words) if (!word.isEmpty()) letters.append(word.charAt(0));
            initials = letters.toString();
        }

        int match(String q) {
            if (q == null || q.isEmpty()) return -1;
            if (label.startsWith(q)) return 0;
            for (String word : words) if (word.startsWith(q)) return 1;
            if (q.length() >= 2 && initials.startsWith(q)) return 2;
            if (label.contains(q)) return 3;
            if (q.length() >= 2 && q.length() <= 5 && shorthand(label, q)) return 4;
            if (q.length() >= 2 && isSubsequence(label, q)) return 4;
            return -1;
        }
    }

    private static final java.util.regex.Pattern BOUNDARIES =
            java.util.regex.Pattern.compile("[^\\p{L}\\p{N}]+");

    /** Every character of {@code q} appears in order inside {@code name}, starting at the start of a word. */
    private static boolean shorthand(String name, String q) {
        char first = q.charAt(0);
        for (int i = 0; i < name.length(); i++) {
            boolean wordStart = i == 0 || !Character.isLetterOrDigit(name.charAt(i - 1));
            if (!wordStart || name.charAt(i) != first) continue;
            int qi = 1;
            for (int j = i + 1; j < name.length() && qi < q.length(); j++) {
                char c = name.charAt(j);
                if (!Character.isWhitespace(c) && c == q.charAt(qi)) qi++;
            }
            if (qi == q.length()) return true;
        }
        return false;
    }

    private static boolean isSubsequence(String name, String q) {
        int qi = 0, lastIdx = -2, run = 0, maxRun = 0;
        for (int i = 0; i < name.length() && qi < q.length(); i++) {
            if (name.charAt(i) == q.charAt(qi)) {
                run = (i == lastIdx + 1) ? run + 1 : 1;
                if (run > maxRun) maxRun = run;
                lastIdx = i;
                qi++;
            }
        }
        if (qi < q.length()) return false;
        return q.length() * 3 >= name.length() || maxRun >= 2;
    }
}
