package dev.mbanucu.phonerouter;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Dark shell palette and small platform-widget factories for the Epic 8 screens. */
final class AppTheme {
  static final int BACKGROUND = Color.parseColor("#09101F");
  static final int HEADER = Color.parseColor("#0D1628");
  static final int SURFACE = Color.parseColor("#121E35");
  static final int SURFACE_BORDER = Color.parseColor("#22334F");
  static final int SURFACE_ALT = Color.parseColor("#1A2944");
  static final int TEXT_PRIMARY = Color.parseColor("#E6EDF7");
  static final int TEXT_SECONDARY = Color.parseColor("#B6C4D8");
  static final int TEXT_MUTED = Color.parseColor("#8293AD");
  static final int ACCENT = Color.parseColor("#38BDF8");
  static final int GREEN = Color.parseColor("#34D399");
  static final int AMBER = Color.parseColor("#FBBF24");
  static final int RED = Color.parseColor("#F87171");
  static final int BUTTON = Color.parseColor("#1B3554");
  static final int DANGER_BUTTON = Color.parseColor("#5A202A");

  private AppTheme() {}

  static int dp(Context context, int value) {
    return Math.round(value * context.getResources().getDisplayMetrics().density);
  }

  static LinearLayout card(Context context) {
    LinearLayout card = new LinearLayout(context);
    card.setOrientation(LinearLayout.VERTICAL);
    int padding = dp(context, 16);
    card.setPadding(padding, padding, padding, padding);
    card.setBackground(rounded(context, SURFACE, SURFACE_BORDER, 16));
    LinearLayout.LayoutParams params =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    params.bottomMargin = dp(context, 12);
    card.setLayoutParams(params);
    return card;
  }

  static GradientDrawable rounded(Context context, int fillColor, int strokeColor, int radiusDp) {
    GradientDrawable drawable = new GradientDrawable();
    drawable.setColor(fillColor);
    drawable.setCornerRadius(dp(context, radiusDp));
    if (strokeColor != 0) {
      drawable.setStroke(dp(context, 1), strokeColor);
    }
    return drawable;
  }

  static TextView text(Context context, String text, float sizeSp, int color, boolean bold) {
    TextView view = new TextView(context);
    view.setText(text);
    view.setTextSize(sizeSp);
    view.setTextColor(color);
    if (bold) {
      view.setTypeface(Typeface.DEFAULT_BOLD);
    }
    return view;
  }

  static TextView headline(Context context, String text) {
    return text(context, text, 20f, TEXT_PRIMARY, true);
  }

  static TextView body(Context context, String text) {
    TextView view = text(context, text, 14f, TEXT_SECONDARY, false);
    view.setLineSpacing(dp(context, 2), 1f);
    return view;
  }

  static TextView sectionLabel(Context context, String text) {
    TextView view = text(context, text.toUpperCase(), 11f, TEXT_MUTED, true);
    view.setLetterSpacing(0.12f);
    return view;
  }

  static TextView pill(Context context, String text, int color) {
    TextView pill = text(context, text, 11f, color, true);
    int paddingX = dp(context, 10);
    int paddingY = dp(context, 4);
    pill.setPadding(paddingX, paddingY, paddingX, paddingY);
    int fill = Color.argb(36, Color.red(color), Color.green(color), Color.blue(color));
    int stroke = Color.argb(110, Color.red(color), Color.green(color), Color.blue(color));
    pill.setBackground(rounded(context, fill, stroke, 20));
    return pill;
  }

  static Button button(
      Context context, String label, int fillColor, View.OnClickListener listener) {
    Button button = new Button(context);
    button.setText(label);
    button.setAllCaps(false);
    button.setTextColor(TEXT_PRIMARY);
    button.setTextSize(14f);
    button.setTypeface(Typeface.DEFAULT_BOLD);
    button.setBackground(rounded(context, fillColor, SURFACE_BORDER, 12));
    int paddingX = dp(context, 14);
    int paddingY = dp(context, 8);
    button.setPadding(paddingX, paddingY, paddingX, paddingY);
    button.setMinimumHeight(dp(context, 44));
    button.setOnClickListener(listener);
    return button;
  }

  static Button dangerButton(Context context, String label, View.OnClickListener listener) {
    Button button = button(context, label, DANGER_BUTTON, listener);
    button.setTextColor(Color.parseColor("#FECACA"));
    return button;
  }
}
