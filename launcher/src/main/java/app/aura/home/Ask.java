package app.aura.home;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * A name, typed with the TV's own keyboard: a small glass card near the top (the keyboard takes the
 * bottom of the screen), the current name already in it and selected, so typing replaces it. Under
 * the field a few suggestions, for naming without the keyboard at all. OK on the keyboard or on a
 * suggestion keeps the name; Back leaves it as it was.
 */
final class Ask extends FrameLayout {
    interface Done {
        void got(String text);
    }

    private GlassFrame card;
    private TextView kicker;
    private EditText field;
    private LinearLayout chips;
    private Done done;
    Runnable onCancel;
    private boolean shown;

    private final Backdrop backdrop;

    Ask(Context c, Backdrop b) {
        super(c);
        setVisibility(GONE);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        setClipChildren(false);
        backdrop = b;
    }

    private void buildContent(Context c, Backdrop b) {
        View dim = new View(c);
        dim.setBackgroundColor(0x99000000);
        dim.setOnClickListener(v -> cancel());
        dim.setFocusable(false);
        addView(dim, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        card = new GlassFrame(c, b, 24, 0.5f);
        if (b == null) card.plainColor = Ui.GLASS_OVERLAY;
        card.setClipContent(false);
        card.setClickable(true);
        card.setFocusable(false);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(22), Ui.dp(18), Ui.dp(22), Ui.dp(20));
        col.setClipChildren(false);
        kicker = Ui.caps(c, 7.5f, 0x99FFFFFF, 0.26f);
        col.addView(kicker);
        field = new EditText(c);
        field.setId(View.generateViewId());
        field.setNextFocusUpId(field.getId());
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        field.setImeOptions(EditorInfo.IME_ACTION_DONE);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});
        field.setTextColor(0xFFFFFFFF);
        field.setHintTextColor(0x66FFFFFF);
        field.setTextSize(17);
        field.setTypeface(Ui.semibold);
        field.setPadding(Ui.dp(16), Ui.dp(8), Ui.dp(16), Ui.dp(8));
        final GradientDrawable box = new GradientDrawable();
        box.setColor(0x1FFFFFFF);
        box.setCornerRadius(Ui.dpf(14));
        box.setStroke(Math.max(1, Ui.hair()), 0x40FFFFFF);
        field.setBackground(box);
        field.setOnFocusChangeListener((v, has) -> {
            box.setStroke(has ? Math.max(1, Ui.dp(1.5f)) : Math.max(1, Ui.hair()), has ? 0xE6FFFFFF : 0x40FFFFFF);
            field.invalidate();
        });
        field.setOnEditorActionListener((v, id, e) -> {
            if (e != null && e.getAction() != KeyEvent.ACTION_DOWN) return true;
            finish(field.getText().toString());
            return true;
        });
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(44));
        fl.topMargin = Ui.dp(10);
        col.addView(field, fl);
        chips = new LinearLayout(c);
        chips.setClipChildren(false);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cl.topMargin = Ui.dp(14);
        col.addView(chips, cl);
        card.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LayoutParams l = new LayoutParams(Ui.dp(Ui.clampW(560)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        l.topMargin = Ui.dp(56);
        addView(card, l);
    }

    /** Fills and submits the field from the phone. */
    void type(String text) {
        if (!shown || text == null || text.isEmpty()) return;
        field.setText(text);
        field.setSelection(field.length());
        finish(field.getText().toString());
    }

    boolean isOpen() {
        return shown;
    }

    /** A PIN: digits only, hidden as they're typed, no suggestions. */
    void showPin(String title, Done d) {
        show(title, "", getContext().getString(R.string.the_parents_pin_then_ok), java.util.Collections.emptyList(), d);
        field.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});
    }

    /** Opens with {@code text} selected, the keyboard up, and {@code suggestions} (up to four) under it. */
    void show(String title, String text, String hint, List<String> suggestions, Done d) {
        if (field == null) buildContent(getContext(), backdrop);
        done = d;
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});
        kicker.setText(title);
        field.setHint(hint);
        field.setText(text);
        field.selectAll();
        chips.removeAllViews();
        for (String s : suggestions) {
            if (chips.getChildCount() >= 4) break;
            Pad p = new Pad(getContext(), null, 14, 0f);
            p.setId(View.generateViewId());
            p.plainColor = 0x1FFFFFFF;
            p.edgeLight = false;
            p.focusScale = 1.06f;
            TextView t = p.tint(Ui.text(getContext(), 12, Ui.semibold, 0xFFFFFFFF), 0.9f);
            t.setText(s);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setMaxWidth(Ui.dp(114));
            t.setPadding(Ui.dp(12), 0, Ui.dp(12), 0);
            t.setGravity(Gravity.CENTER);
            p.addView(t, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            p.onClick = () -> finish(s);
            LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(32));
            if (chips.getChildCount() > 0) pl.leftMargin = Ui.dp(8);
            chips.addView(p, pl);
        }
        int chipCount = chips.getChildCount();
        chips.setVisibility(chipCount > 0 ? VISIBLE : GONE);
        field.setNextFocusDownId(chipCount > 0 ? chips.getChildAt(0).getId() : field.getId());
        for (int i = 0; i < chipCount; i++) {
            View chip = chips.getChildAt(i);
            int self = chip.getId();
            chip.setNextFocusLeftId(i == 0 ? self : chips.getChildAt(i - 1).getId());
            chip.setNextFocusRightId(i == chipCount - 1 ? self : chips.getChildAt(i + 1).getId());
            chip.setNextFocusUpId(field.getId());
            chip.setNextFocusDownId(self);
        }
        shown = true;
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
        setVisibility(VISIBLE);
        boolean calm = Ui.calm();
        animate().cancel();
        setAlpha(0f);
        animate().alpha(1f).setDuration(calm ? Ui.LOW_FOCUS_IN : 220).setStartDelay(0)
                .setInterpolator(calm ? Ui.EASE_DECEL : Ui.SOFT).withEndAction(null).start();
        card.animate().cancel();
        if (calm) {
            card.setTranslationY(0f);
        } else {
            card.setTranslationY(-Ui.dp(14));
            card.animate().translationY(0f).setDuration(420).setStartDelay(0).setInterpolator(Ui.EMPHASIZED).start();
        }
        field.requestFocus();
        field.post(() -> {
            // shut again before this ran: a keyboard now would take the remote over home
            if (!shown) return;
            Compat.keyboard(field, true);
        });
    }

    /** Back: nothing changes. */
    void cancel() {
        boolean was = shown;
        done = null;
        hide();
        if (was && onCancel != null) onCancel.run();
    }

    private void finish(String text) {
        if (!shown) return;
        Done d = done;
        done = null;
        hide();
        String t = text == null ? "" : text.trim().replaceAll("\\s+", " ");
        if (d != null && !t.isEmpty()) {
            d.got(t);
        } else if (onCancel != null) {
            onCancel.run();
        }
    }

    private void hide() {
        if (!shown) return;
        shown = false;
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        Compat.keyboard(field, false);
        field.clearFocus();
        card.animate().cancel();
        animate().cancel();
        animate().alpha(0f).setDuration(Ui.calm() ? Ui.CLOSE : 180).setStartDelay(0).setInterpolator(Ui.SOFT).withEndAction(() -> {
            if (!shown) setVisibility(GONE);
        }).start();
    }
}
