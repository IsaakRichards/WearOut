package io.github.isaakrichards.wearout;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Writes one text. Nothing goes out until Send is tapped, with the recipient and words on screen. */
public final class ComposeActivity extends Activity implements Texts.Screen {
    private static final String[] QUICK = {"On my way", "Yes", "No", "Can't talk now", "Call you later"};
    private static final int MAX_TEXT = 1000; // the helper refuses more

    private Drafts drafts;
    private Drafts.Draft draft;
    private EditText text;
    private Button send;
    private Button discard;
    private TextView status;
    private LinearLayout quick;
    private boolean done;

    static Intent intent(Context context, Texts.Person person, int notification) {
        return new Intent(context, ComposeActivity.class)
                .setData(Uri.fromParts("smsto", person.to, null)) // keeps intents for different people apart
                .putExtra("name", person.name)
                .putExtra("account", person.account)
                .putExtra("notification", notification);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        drafts = new Drafts(this);
        String to = getIntent().getData().getSchemeSpecificPart();
        draft = drafts.get(to);
        if (draft == null) {
            draft = new Drafts.Draft();
            draft.to = to;
        }
        draft.name = getIntent().getStringExtra("name");
        String account = getIntent().getStringExtra("account");
        if (account != null && !account.isEmpty()) draft.account = account;
        int notification = getIntent().getIntExtra("notification", 0);
        if (notification != 0) draft.notification = notification;

        LinearLayout column = Ui.column(this);
        Ui.text(column, 16).setText("To " + draft.name);
        if (!draft.name.equals(to)) Ui.text(column, 12).setText(to);

        text = new EditText(this);
        text.setHint("Type or speak");
        text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        text.setFilters(new InputFilter[] {new InputFilter.LengthFilter(MAX_TEXT)});
        text.setText(draft.text);
        text.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                if (s.toString().equals(draft.text)) return;
                draft.text = s.toString();
                draft.id = ""; // a different text
                draft.state = Drafts.WRITING;
                draft.why = "";
                refresh();
            }
        });
        column.addView(text, Ui.fullWidth());

        send = Ui.button(column, "Send", v -> send());
        status = Ui.text(column, 13);
        quick = new LinearLayout(this);
        quick.setOrientation(LinearLayout.VERTICAL);
        for (String answer : QUICK) {
            Ui.button(quick, answer, v -> {
                String before = text.getText().toString().trim();
                text.setText(before.isEmpty() ? answer : before + " " + answer);
                text.setSelection(text.length());
            });
        }
        column.addView(quick, Ui.fullWidth());
        discard = Ui.button(column, "Delete draft", v -> {
            done = true;
            drafts.remove(draft.to);
            finish();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        Texts texts = texts();
        if (texts != null) texts.screen = this;
        onTextsChanged();
    }

    @Override
    protected void onPause() {
        Texts texts = texts();
        if (texts != null && texts.screen == this) texts.screen = null;
        if (!done && !draft.state.equals(Drafts.SENDING)) {
            if (draft.text.trim().isEmpty()) drafts.remove(draft.to);
            else drafts.save(draft);
        }
        super.onPause();
    }

    private void send() {
        if (draft.text.trim().isEmpty()) return;
        Texts texts = texts();
        if (texts == null) {
            draft.why = "The bridge is off. Kept as a draft.";
            drafts.save(draft);
            refresh();
            return;
        }
        texts.send(draft);
    }

    @Override
    public void onTextsChanged() {
        if (done) return;
        Drafts.Draft saved = drafts.get(draft.to);
        // The answer may have come while this screen was hidden.
        if (draft.state.equals(Drafts.SENDING) && saved == null) {
            onSent(draft.to, false);
            return;
        }
        if (saved != null && !saved.id.isEmpty() && saved.id.equals(draft.id)) {
            draft.state = saved.state;
            draft.why = saved.why;
        }
        refresh();
    }

    @Override
    public boolean isShowing(String to) {
        return to.equals(draft.to);
    }

    @Override
    public void onSent(String to, boolean confirmed) {
        if (done || !to.equals(draft.to)) return;
        done = true;
        Toast.makeText(this, confirmed ? "Sent" : "Passed to the phone", Toast.LENGTH_SHORT).show();
        finish();
    }

    private void refresh() {
        boolean sending = draft.state.equals(Drafts.SENDING);
        boolean empty = draft.text.trim().isEmpty();
        text.setEnabled(!sending);
        send.setEnabled(!sending && !empty);
        send.setText(sending ? "Sending…" : draft.state.equals(Drafts.UNSURE) ? "Send again" : "Send");
        quick.setVisibility(sending ? View.GONE : View.VISIBLE);
        discard.setVisibility(sending || empty ? View.GONE : View.VISIBLE);
        Texts texts = texts();
        String note = draft.why;
        if (note.isEmpty() && (texts == null || !texts.isReady())) {
            note = "Not connected to the phone. You can still write a draft.";
        }
        status.setText(note);
        status.setVisibility(note.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private static Texts texts() {
        return BridgeService.instance == null ? null : BridgeService.instance.texts;
    }
}
