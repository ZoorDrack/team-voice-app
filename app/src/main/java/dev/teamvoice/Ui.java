package dev.teamvoice;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;

import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

final class Ui {
    static final int BG = 0xff2b3449, PANEL = 0xff192135, TILE = 0xff35425b;
    static final int LINE = 0xff455371, TEXT = 0xfff5f8ff, SUB = 0xffb9c7df;
    static final int ACCENT = 0xff66baff, BLUE = 0xff136be3, ACTIVE = 0xff173e68;
    static final int RED = 0xffff8e96, AMBER = 0xffffc375;

    final Activity activity;
    final Artwork artwork;
    final float density;
    Ui(Activity activity) {
        this.activity = activity;
        artwork = new Artwork(activity);
        density = activity.getResources().getDisplayMetrics().density;
    }

    int dp(int value) { return Math.round(density * value); }

    LinearLayout line(boolean vertical) {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        layout.setGravity(vertical ? Gravity.START : Gravity.CENTER_VERTICAL);
        return layout;
    }

    void pad(View view, int x, int y) { view.setPadding(dp(x), dp(y), dp(x), dp(y)); }

    void gap(LinearLayout parent, int size) {
        parent.addView(new View(activity), dp(size), dp(size));
    }

    void add(LinearLayout parent, View view, int height) {
        parent.addView(view, MATCH_PARENT, height == 0 ? WRAP_CONTENT : dp(height));
    }

    void fill(LinearLayout parent, View view) {
        boolean col = parent.getOrientation() == LinearLayout.VERTICAL;
        parent.addView(view, new LinearLayout.LayoutParams(col ? MATCH_PARENT : 0, col ? 0 : WRAP_CONTENT, 1));
    }

    GradientDrawable box(int color, int radius, int border) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        if (border != 0) shape.setStroke(dp(1), border);
        return shape;
    }

    Drawable touch(int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x29ffffff), box(color, radius, 0),
                box(Color.WHITE, radius, 0));
    }

    TextView text(String s, int size, int color, boolean bold) {
        TextView t = new TextView(activity);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(size);
        if (bold) t.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    TextView oneLine(String s, int size, int color, boolean bold) {
        TextView t = text(s, size, color, bold);
        t.setSingleLine();
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    TextView centeredTitle(String s, int size) {
        TextView title = text(s, size, TEXT, true);
        title.setGravity(Gravity.CENTER);
        return title;
    }

    TextView label(String s) {
        TextView t = text(s, 12, SUB, true);
        t.setLetterSpacing(0.08f);
        return t;
    }

    TextView button(String s, int bg, int fg, View.OnClickListener action) {
        TextView t = text(s, 16, fg, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(touch(bg, 15));
        pad(t, 10, 13);
        t.setMinHeight(dp(52));
        t.setFocusable(true);
        t.setOnClickListener(action);
        return t;
    }

    Drawable icon(int res, int color, int size) {
        Drawable d = activity.getDrawable(res).mutate();
        d.setTint(color);
        d.setBounds(0, 0, dp(size), dp(size));
        return d;
    }

    ImageView image(int res, int color, int size) {
        ImageView view = new ImageView(activity);
        view.setImageDrawable(icon(res, color, size));
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return view;
    }

    ImageView action(int res, String description, int color, View.OnClickListener click) {
        ImageView view = image(res, color, 22);
        view.setBackground(touch(TILE, 15));
        view.setContentDescription(description);
        view.setFocusable(true);
        pad(view, 12, 12);
        view.setOnClickListener(click);
        return view;
    }

    EditText field(String hint, int res, int type) {
        EditText input = new EditText(activity);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | type);
        input.setHint(hint);
        input.setContentDescription(hint);
        input.setTextColor(TEXT);
        input.setHintTextColor(0xff8392ab);
        input.setTextSize(16);
        input.setMinHeight(dp(56));
        StateListDrawable shape = new StateListDrawable();
        shape.addState(new int[]{android.R.attr.state_focused}, box(PANEL, 14, ACCENT));
        shape.addState(new int[]{}, box(PANEL, 14, LINE));
        input.setBackground(shape);
        input.setCompoundDrawables(icon(res, SUB, 21), null, null, null);
        input.setCompoundDrawablePadding(dp(13));
        pad(input, 16, 12);
        return input;
    }

    AlertDialog dialog(String title, View body, Runnable accept, String ok) {
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(body);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(title).setView(scroll)
                .setPositiveButton(ok, (d, which) -> accept.run())
                .setNegativeButton("Отмена", null).create();
        dialog.show();
        return dialog;
    }

    void brand(LinearLayout bar) {
        bar.addView(image(R.drawable.wave, ACCENT, 23), dp(23), dp(23));
        gap(bar, 9);
        TextView name = text("TeamVoice", 19, TEXT, true);
        name.setMaxLines(1);
        name.setAutoSizeTextTypeUniformWithConfiguration(11, 19, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        bar.addView(name, new LinearLayout.LayoutParams(0, dp(46), 1));
    }

    void shadow(TextView text) {
        text.setShadowLayer(dp(4), 0, dp(1), 0xff000712);
    }
}
