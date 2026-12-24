package io.github.isaakrichards.wearout;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** The few view helpers that every screen shares. */
final class Ui {
    private Ui() {}

    /** Shows one scrolling column that keeps clear of the round screen's edge. */
    static LinearLayout column(Activity activity) {
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        int side = activity.getResources().getDisplayMetrics().widthPixels / 9;
        column.setPadding(side, side * 2, side, side * 3);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(column);
        activity.setContentView(scroll);
        scroll.setFocusableInTouchMode(true);
        scroll.requestFocus(); // the crown scrolls whichever view has focus
        return column;
    }

    static TextView text(LinearLayout parent, int sp) {
        TextView view = new TextView(parent.getContext());
        view.setTextSize(sp);
        view.setGravity(Gravity.CENTER);
        parent.addView(view, fullWidth());
        return view;
    }

    static Button button(LinearLayout parent, String label, View.OnClickListener onClick) {
        Button view = new Button(parent.getContext());
        view.setText(label);
        view.setAllCaps(false);
        view.setOnClickListener(onClick);
        parent.addView(view, fullWidth());
        return view;
    }

    static LinearLayout.LayoutParams fullWidth() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }
}
