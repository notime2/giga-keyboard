package com.dot.gigaime;

import android.content.Context;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.Executors;

final class ModelStore {
    private static final java.util.concurrent.Executor WORK = Executors.newSingleThreadExecutor();
    static volatile boolean busy;
    static volatile String status = "";
    private static final String VERIFIED = "verified-" + ModelSpec.MODEL_SHA;

    static File dir(Context c) { return new File(c.getNoBackupFilesDir(), "gigaam-v4-ctc-e2e"); }

    static boolean ready(Context c) {
        File d = dir(c);
        return new File(d, VERIFIED).isFile() && new File(d, ModelSpec.MODEL).isFile()
            && new File(d, ModelSpec.TOKENS).isFile();
    }

    static synchronized void download(Context c) {
        Context app = c.getApplicationContext();
        if (busy || ready(app)) return;
        busy = true;
        status = "Подготовка загрузки…";
        WORK.execute(() -> {
            File d = dir(app);
            try {
                if (!d.isDirectory() && !d.mkdirs()) throw new IOException("Не удалось создать папку");
                if (d.getUsableSpace() < 290_000_000) throw new IOException("Нужно около 300 МБ свободного места");
                fetch(d, ModelSpec.TOKENS, ModelSpec.TOKENS_SHA, 128_000, false);
                fetch(d, ModelSpec.MODEL, ModelSpec.MODEL_SHA, 270_000_000, true);
                if (!new File(d, VERIFIED).createNewFile() && !new File(d, VERIFIED).isFile())
                    throw new IOException("Не удалось отметить проверку модели");
                status = "GigaAM v4 готова. Диктовка работает без интернета.";
            } catch (Exception e) {
                status = "Загрузка не завершена: " + (e instanceof IOException ? e.getMessage() : "ошибка проверки") + ". Можно повторить.";
            } finally { busy = false; }
        });
    }

    private static void fetch(File dir, String name, String sha, long maxBytes, boolean large) throws Exception {
        File out = new File(dir, name);
        File tmp = new File(dir, name + ".part");
        if (tmp.exists() && !tmp.delete()) throw new IOException("не удалось очистить временный файл");
        URL url = new URL(ModelSpec.BASE + name);
        HttpURLConnection connection = null;
        try {
            int redirects = 0;
            for (;;) {
                if (!"https".equals(url.getProtocol())) throw new IOException("небезопасное перенаправление");
                connection = (HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(20000);
                connection.setReadTimeout(30000);
                connection.setInstanceFollowRedirects(false);
                int code = connection.getResponseCode();
                if (code >= 300 && code < 400 && redirects++ < 6) {
                    String next = connection.getHeaderField("Location");
                    if (next == null) throw new IOException("неполное перенаправление");
                    URL resolved = new URL(url, next);
                    connection.disconnect(); connection = null;
                    url = resolved;
                    continue;
                }
                if (code != 200) throw new IOException("сервер вернул HTTP " + code);
                break;
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long count = 0;
            try (InputStream in = connection.getInputStream(); FileOutputStream bytes = new FileOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024]; int n;
                long last = -1;
                while ((n = in.read(buf)) != -1) {
                    count += n;
                    if (count > maxBytes) throw new IOException("размер файла превышает ожидаемый");
                    digest.update(buf, 0, n);
                    bytes.write(buf, 0, n);
                    if (large && last != count / 1_000_000) {
                        last = count / 1_000_000;
                        status = "Загружено " + last + " МБ из ≈242 МБ…";
                    }
                }
                bytes.getFD().sync();
            }
            StringBuilder got = new StringBuilder(64);
            for (byte b : digest.digest()) got.append(String.format(Locale.US, "%02x", b & 255));
            if (!sha.contentEquals(got)) throw new IOException("контрольная сумма не совпала");
            if (!tmp.renameTo(out)) throw new IOException("не удалось сохранить файл");
        } finally {
            if (connection != null) connection.disconnect();
            if (tmp.exists()) tmp.delete();
        }
    }
}
