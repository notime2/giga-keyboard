package com.dot.gigafixture;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;

public final class FixtureActivity extends Activity {
    EditText normal, privateText, password, url, privateUrl;
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        normal = new EditText(this);
        normal.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        normal.setHint("Normal editor");
        root.addView(normal);
        privateText = new EditText(this);
        privateText.setInputType(InputType.TYPE_CLASS_TEXT);
        privateText.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        privateText.setHint("Incognito editor");
        root.addView(privateText);
        password = new EditText(this);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setHint("Password editor");
        root.addView(password);
        url = new EditText(this);
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        url.setHint("Address bar");
        root.addView(url);
        privateUrl = new EditText(this);
        privateUrl.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        privateUrl.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        privateUrl.setHint("Incognito address bar");
        root.addView(privateUrl);
        setContentView(root);
    }
}
