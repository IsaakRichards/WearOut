package io.github.isaakrichards.wearout;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Drafts, then people to text: recent chats and favourites, or the results of a search. */
public final class PeopleActivity extends Activity implements Texts.Screen {
    private static final int TYPING_PAUSE_MS = 500;

    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout draftList;
    private LinearLayout peopleList;
    private TextView status;
    private String query = "";
    private boolean wasReady;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout column = Ui.column(this);
        draftList = list(column);

        Ui.text(column, 16).setText("New message");
        EditText search = new EditText(this);
        search.setHint("Name or number");
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PERSON_NAME);
        search.setSingleLine();
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                query = s.toString().trim();
                main.removeCallbacksAndMessages(null);
                main.postDelayed(PeopleActivity.this::ask, TYPING_PAUSE_MS);
                showPeople();
            }
        });
        column.addView(search, Ui.fullWidth());
        status = Ui.text(column, 13);
        peopleList = list(column);
    }

    private LinearLayout list(LinearLayout parent) {
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        parent.addView(list, Ui.fullWidth());
        return list;
    }

    @Override
    protected void onResume() {
        super.onResume();
        Texts texts = texts();
        if (texts != null) texts.screen = this;
        wasReady = false;
        onTextsChanged();
    }

    @Override
    protected void onPause() {
        Texts texts = texts();
        if (texts != null && texts.screen == this) texts.screen = null;
        main.removeCallbacksAndMessages(null);
        super.onPause();
    }

    private void ask() {
        Texts texts = texts();
        if (texts != null && texts.isReady()) texts.find(query);
    }

    @Override
    public void onTextsChanged() {
        Texts texts = texts();
        boolean ready = texts != null && texts.isReady();
        if (ready && !wasReady) ask();
        wasReady = ready;
        showDrafts();
        showPeople();
    }

    @Override
    public boolean isShowing(String to) {
        return false;
    }

    @Override
    public void onSent(String to, boolean confirmed) {}

    private void showDrafts() {
        draftList.removeAllViews();
        for (Drafts.Draft d : new Drafts(this).all()) {
            if (draftList.getChildCount() == 0) Ui.text(draftList, 16).setText("Drafts");
            String note = d.state.equals(Drafts.SENDING) ? "Sending… " : "";
            Ui.button(draftList, d.name + "\n" + note + shorten(d.text), v -> open(d.person()));
        }
    }

    private void showPeople() {
        Texts texts = texts();
        boolean ready = texts != null && texts.isReady();
        boolean current = ready && query.equals(texts.peopleQuery);
        status.setText(!ready ? "Not connected to the phone. Type a number to write a draft."
                : !current ? "Looking…"
                : !texts.peopleProblem.isEmpty() ? texts.peopleProblem
                : texts.people.isEmpty() ? "Nobody found" : "");

        peopleList.removeAllViews();
        String number = TextProtocol.number(query);
        if (number != null) {
            Ui.button(peopleList, "Text " + number, v -> open(new Texts.Person("", number, "")));
        }
        if (!current) return;
        for (Texts.Person p : texts.people) {
            Ui.button(peopleList, p.name.equals(p.to) ? p.to : p.name + "\n" + p.to, v -> open(p));
        }
    }

    private void open(Texts.Person person) {
        startActivity(ComposeActivity.intent(this, person, 0));
    }

    private static String shorten(String text) {
        return text.length() <= 40 ? text : text.substring(0, 39) + "…";
    }

    private static Texts texts() {
        return BridgeService.instance == null ? null : BridgeService.instance.texts;
    }
}
