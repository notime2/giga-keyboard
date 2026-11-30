package com.dot.gigaime;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Switch;
import android.widget.EditText;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import java.io.IOException;

public final class SetupActivity extends Activity {
    static final String PRIVATE_VOICE_DEMO="com.dot.gigaime.voice_demo";
    private static final int IMPORT_DICTIONARY = 8, EXPORT_DICTIONARY = 9;
    private static boolean dictionaryBusy;
    private static String dictionaryMessage = "";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView modelStatus, microphoneStatus, swipeStatus, dictionaryStatus;
    private Button modelButton, microphoneButton;
    private SharedPreferences dictionary;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            boolean modelReady = ModelStore.ready(SetupActivity.this);
            boolean permission = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            modelStatus.setText(modelReady ? "Модель готова. Можно диктовать офлайн." :
                (ModelStore.status.isEmpty() ? "Модель ещё не скачана." : ModelStore.status));
            modelButton.setEnabled(!ModelStore.busy && !modelReady);
            microphoneButton.setEnabled(!permission);
            microphoneStatus.setText(permission ? "Микрофон разрешён." : "Микрофон включается только по нажатию на клавишу.");
            if(swipeStatus!=null) {
                String status=SwipePrefs.enabled(SetupActivity.this) ? SwipeStatus.get() : "Свайп выключен.";
                if(!status.contentEquals(swipeStatus.getText())) swipeStatus.setText(status);
            }
            if (!dictionaryMessage.contentEquals(dictionaryStatus.getText())) dictionaryStatus.setText(dictionaryMessage);
            ui.postDelayed(this, 400);
        }
    };
    private int dp(float x) { return Math.round(x * getResources().getDisplayMetrics().density); }
    private TextView text(LinearLayout parent, String value, int size, boolean bold) {
        TextView v = new TextView(this);
        v.setText(value); v.setTextSize(size); v.setTextColor(Color.rgb(24,34,60));
        v.setPadding(0, dp(8), 0, dp(5));
        if (bold) v.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        parent.addView(v);
        return v;
    }
    private Button button(LinearLayout parent, String title, View.OnClickListener click) {
        Button b = new Button(this);
        b.setAllCaps(false); b.setText(title); b.setOnClickListener(click);
        parent.addView(b, new LinearLayout.LayoutParams(-1, -2));
        return b;
    }
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        dictionary = PersonalDictionary.prefs(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.rgb(244,246,252));
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return WindowInsets.CONSUMED;
        });
        scroll.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(24), dp(24), dp(24), dp(24));
        scroll.addView(content);
        text(content, getString(R.string.app_name), 30, true);
        text(content, "Русская раскладка и локальная диктовка GigaAM v4", 17, false);
        text(content, "1. Скачайте модель", 19, true);
        modelStatus = text(content, "", 15, false);
        modelButton = button(content, "Скачать модель • около 242 МБ", v -> {
            ModelStore.download(this); ui.removeCallbacks(refresh); refresh.run();
        });
        text(content, "2. Разрешите микрофон", 19, true);
        microphoneStatus = text(content, "", 15, false);
        microphoneButton = button(content, "Дать доступ к микрофону", v ->
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 7));
        text(content, "3. Включите клавиатуру в Android", 19, true);
        button(content, "Открыть настройки клавиатур", v -> startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)));
        button(content, "Выбрать клавиатуру", v -> getSystemService(InputMethodManager.class).showInputMethodPicker());
        text(content, "Свайп по буквам", 19, true);
        Switch glide = new Switch(this);
        glide.setText("Набор свайпом");
        glide.setMinHeight(dp(48));
        glide.setChecked(SwipePrefs.enabled(this));
        glide.setOnCheckedChangeListener((v, checked) -> SwipePrefs.enabled(this, checked));
        content.addView(glide, new LinearLayout.LayoutParams(-1, -2));
        text(content, "Выбери ГигаКлавиатуру, коснись поля ниже и проведи по буквам «п-р-и-в-е-т» одним движением. Когда отпустишь палец, появится слово.", 15, false);
        EditText scratch = new EditText(this);
        scratch.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        scratch.setId(R.id.voice_demo);
        scratch.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        scratch.setPrivateImeOptions(PRIVATE_VOICE_DEMO);
        // Demo text is discarded when Activity is destroyed, not saved in a Bundle.
        scratch.setSaveEnabled(false);
        scratch.setHint("Проверка свайпа и диктовки");
        content.addView(scratch, new LinearLayout.LayoutParams(-1, -2));
        swipeStatus=text(content,"",14,false);
        swipeStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.setFocusableInTouchMode(true);
        content.requestFocus();
        text(content, "Личный словарь", 19, true);
        text(content, "Импортируйте .txt из экспорта или создайте файл в UTF-8 по примеру ниже. По одному слову на строку: ru или en, затем Tab (табуляция), затем слово. Запятые не нужны.", 15, false);
        text(content, DictionaryBackup.HEADER + "\nru\tёлочка\nen\tkeyboard\n" + DictionaryBackup.END, 15, false);
        text(content, "Импорт добавляет новые слова и не удаляет уже сохранённые.", 15, false);
        button(content, "Экспортировать словарь", v -> pickDictionaryFile(EXPORT_DICTIONARY));
        button(content, "Импортировать словарь", v -> pickDictionaryFile(IMPORT_DICTIONARY));
        button(content, "Очистить словарь", v -> confirmDictionaryClear());
        dictionaryStatus = text(content, dictionaryMessage, 15, false);
        dictionaryStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        text(content, "Как диктовать", 19, true);
        text(content, "В поле выше или в другом приложении нажмите микрофон справа от пробела, произнесите фразу и нажмите его снова. За раз до " + ModelSpec.MAX_SECONDS + " секунд. Текст не отправляется автоматически.", 15, false);
        text(content, "RU/EN меняет раскладку, удержание «е» вводит «ё», двойной пробел ставит точку. Двойной Shift включает и выключает Caps Lock. Удерживайте ⌫ для посимвольного удаления. Удержите «123» и, не отрывая палец, проведите к нужному знаку. В разделе «123» клавиша «=\\<» открывает вторую страницу символов.", 15, false);
        text(content, "Интернет нужен только для загрузки модели. Запись и текст не отправляются. В личном словаре хранятся слова, которые вы добавили через «+» или импортировали из файла. В полях пароля микрофон выключен.", 15, false);
        setContentView(scroll);
        scroll.requestApplyInsets();
    }

    private void dictionaryStatus(String message) {
        dictionaryMessage = message;
        dictionaryStatus.setText(message);
    }

    private void pickDictionaryFile(int request) {
        if (dictionaryBusy) return;
        boolean export = request == EXPORT_DICTIONARY;
        Intent picker = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(export ? "text/plain" : "*/*");
        if (export) picker.putExtra(Intent.EXTRA_TITLE, "giga-personal-dictionary.txt");
        try {
            startActivityForResult(picker, request);
        } catch (ActivityNotFoundException e) {
            dictionaryStatus("Не удалось открыть выбор файлов. Проверьте, что приложение «Файлы» доступно.");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if ((request != IMPORT_DICTIONARY && request != EXPORT_DICTIONARY) || result != RESULT_OK || dictionaryBusy) return;
        Uri file = data == null ? null : data.getData();
        if (file == null || !ContentResolver.SCHEME_CONTENT.equals(file.getScheme())) {
            dictionaryStatus("Не удалось открыть файл. Выберите файл ещё раз.");
            return;
        }
        boolean export = request == EXPORT_DICTIONARY;
        DictionaryBackup snapshot = export ? PersonalDictionary.snapshot(dictionary) : null;
        dictionaryBusy = true;
        dictionaryStatus(export ? "Экспорт словаря…" : "Импорт словаря…");
        new Thread(() -> {
            try {
                if (export) {
                    try (var output = getContentResolver().openOutputStream(file, "wt")) {
                        if (output == null) throw new IOException();
                        snapshot.write(output);
                    }
                    ui.post(() -> finishDictionaryOperation("Словарь сохранён в файл."));
                } else {
                    DictionaryBackup incoming;
                    try (var input = getContentResolver().openInputStream(file)) {
                        if (input == null) throw new IOException();
                        incoming = DictionaryBackup.read(input);
                    }
                    ui.post(() -> {
                        int added = PersonalDictionary.merge(dictionary, incoming);
                        finishDictionaryOperation(added < 0
                            ? "Словарь не изменён: максимум " + WordLexicon.CAP + " слов на язык."
                            : added == 0 ? "Новых слов в файле нет." : "Добавлено слов: " + added);
                    });
                }
            } catch (IOException | SecurityException e) {
                ui.post(() -> finishDictionaryOperation(export
                    ? "Не удалось сохранить словарь. Выберите другое место для файла."
                    : "Не удалось импортировать словарь. Выберите .txt из экспорта или проверьте формат по примеру выше."));
            }
        }, "dictionary-file").start();
    }

    private void finishDictionaryOperation(String message) {
        dictionaryBusy = false;
        dictionaryStatus(message);
    }

    private void confirmDictionaryClear() {
        if (dictionaryBusy) return;
        if (PersonalDictionary.words(dictionary, true).isEmpty() && PersonalDictionary.words(dictionary, false).isEmpty()) {
            dictionaryStatus("Личный словарь уже пуст.");
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle("Очистить личный словарь?")
            .setMessage("Удалятся все добавленные русские и английские слова. Встроенные словари не изменятся. Вернуть слова можно только из файла экспорта.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Очистить", (dialog, which) -> {
                if (dictionaryBusy) return;
                PersonalDictionary.clear(dictionary);
                dictionaryStatus("Личный словарь очищен.");
            })
            .show();
    }

    @Override protected void onResume() { super.onResume(); ui.removeCallbacks(refresh); refresh.run(); }
    @Override protected void onPause() { ui.removeCallbacks(refresh); super.onPause(); }
}
