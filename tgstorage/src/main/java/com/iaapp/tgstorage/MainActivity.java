package com.iaapp.tgstorage;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.widget.*;
import org.drinkless.tdlib.Client;
import org.drinkless.tdlib.TdApi;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Telegram como armazenamento: partes de 1 GB nas Mensagens Salvas, via conta de usuário (TDLib). */
public class MainActivity extends Activity {
    static final long PART = 1024L * 1024 * 1024; // shortcut: limite do Telegram é 2 GB (4 GB Premium)
    static final int OPEN = 1, SAVE = 2;

    Client client;
    long me;
    volatile boolean ready;
    final ConcurrentHashMap<Long, CountDownLatch> sends = new ConcurrentHashMap<>();
    final ConcurrentHashMap<Long, String> sendErr = new ConcurrentHashMap<>();
    SharedPreferences prefs;
    EditText apiId, apiHash, input;
    Button ok, up, ls;
    TextView status;
    String pendingName; // arquivo escolhido p/ baixar
    TreeMap<String, TreeMap<Integer, TdApi.Message>> found = new TreeMap<>();
    TreeMap<String, Integer> totals = new TreeMap<>();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("tg", MODE_PRIVATE);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(32, 32, 32, 32);
        apiId = field(l, "api_id (my.telegram.org)", prefs.getString("id", ""), InputType.TYPE_CLASS_NUMBER);
        apiHash = field(l, "api_hash", prefs.getString("hash", ""), InputType.TYPE_CLASS_TEXT);
        input = field(l, "Telefone (+55...)", "", InputType.TYPE_CLASS_TEXT);
        ok = btn(l, "Entrar", v -> start());
        up = btn(l, "Enviar arquivo", v -> pick(OPEN));
        ls = btn(l, "Listar / Baixar", v -> list());
        up.setEnabled(false); ls.setEnabled(false);
        status = new TextView(this);
        l.addView(status);
        setContentView(new ScrollView(this) {{ addView(l); }});
    }

    EditText field(LinearLayout l, String hint, String v, int type) {
        EditText e = new EditText(this);
        e.setHint(hint); e.setText(v); e.setInputType(type); e.setSingleLine();
        l.addView(e);
        return e;
    }

    Button btn(LinearLayout l, String t, android.view.View.OnClickListener c) {
        Button x = new Button(this);
        x.setText(t); x.setOnClickListener(c);
        l.addView(x);
        return x;
    }

    void say(String s) { runOnUiThread(() -> status.setText(s)); }

    // ---------- login ----------
    String step = "phone";

    void start() {
        if (client == null) {
            prefs.edit().putString("id", apiId.getText().toString()).putString("hash", apiHash.getText().toString()).apply();
            client = Client.create(this::onUpdate, null, null);
            say("Conectando...");
            return;
        }
        String t = input.getText().toString().trim();
        input.setText("");
        if (step.equals("phone")) send(new TdApi.SetAuthenticationPhoneNumber(t, null));
        else if (step.equals("code")) send(new TdApi.CheckAuthenticationCode(t));
        else if (step.equals("pass")) send(new TdApi.CheckAuthenticationPassword(t));
    }

    void send(TdApi.Function<?> f) {
        client.send(f, r -> { if (r instanceof TdApi.Error) say("Erro: " + ((TdApi.Error) r).message); });
    }

    void onUpdate(TdApi.Object o) {
        if (o instanceof TdApi.UpdateAuthorizationState) {
            TdApi.AuthorizationState s = ((TdApi.UpdateAuthorizationState) o).authorizationState;
            if (s instanceof TdApi.AuthorizationStateWaitTdlibParameters) {
                TdApi.SetTdlibParameters p = new TdApi.SetTdlibParameters();
                p.databaseDirectory = new File(getFilesDir(), "td").getPath();
                p.filesDirectory = new File(getFilesDir(), "tdfiles").getPath();
                p.useMessageDatabase = true; p.useFileDatabase = true; p.useChatInfoDatabase = true;
                p.apiId = Integer.parseInt(prefs.getString("id", "0"));
                p.apiHash = prefs.getString("hash", "");
                p.systemLanguageCode = "pt"; p.deviceModel = "Android"; p.systemVersion = "1"; p.applicationVersion = "1.0";
                send(p);
            } else if (s instanceof TdApi.AuthorizationStateWaitPhoneNumber) {
                step = "phone"; ask("Telefone (+55...)", "Digite o telefone e toque em Entrar");
            } else if (s instanceof TdApi.AuthorizationStateWaitCode) {
                step = "code"; ask("Código recebido no Telegram", "Digite o código e toque em Entrar");
            } else if (s instanceof TdApi.AuthorizationStateWaitPassword) {
                step = "pass"; ask("Senha da verificação em 2 etapas", "Digite a senha e toque em Entrar");
            } else if (s instanceof TdApi.AuthorizationStateReady) {
                client.send(new TdApi.GetMe(), r -> {
                    me = ((TdApi.User) r).id;
                    client.send(new TdApi.CreatePrivateChat(me, false), c -> {
                        ready = true;
                        runOnUiThread(() -> { up.setEnabled(true); ls.setEnabled(true); ok.setEnabled(false); });
                        say("Pronto. Arquivos vão para as suas Mensagens Salvas.");
                    });
                });
            }
        } else if (o instanceof TdApi.UpdateMessageSendSucceeded) {
            done(((TdApi.UpdateMessageSendSucceeded) o).oldMessageId, null);
        } else if (o instanceof TdApi.UpdateMessageSendFailed) {
            TdApi.UpdateMessageSendFailed f = (TdApi.UpdateMessageSendFailed) o;
            done(f.oldMessageId, f.error.message);
        } else if (o instanceof TdApi.UpdateFile) {
            TdApi.File f = ((TdApi.UpdateFile) o).file;
            if (f.size > 0 && f.remote != null && f.remote.isUploadingActive)
                say("Enviando... " + (f.remote.uploadedSize * 100 / f.size) + "%");
        }
    }

    void ask(String hint, String msg) {
        runOnUiThread(() -> { input.setHint(hint); input.setInputType(InputType.TYPE_CLASS_TEXT); });
        say(msg);
    }

    void done(long id, String err) {
        if (err != null) sendErr.put(id, err);
        CountDownLatch c = sends.get(id);
        if (c != null) c.countDown();
    }

    /** Chamada síncrona; só fora da thread de UI. */
    TdApi.Object call(TdApi.Function<?> f) throws Exception {
        BlockingQueue<TdApi.Object> q = new ArrayBlockingQueue<>(1);
        client.send(f, q::add);
        TdApi.Object r = q.take();
        if (r instanceof TdApi.Error) throw new IOException(((TdApi.Error) r).message);
        return r;
    }

    // ---------- enviar ----------
    void pick(int code) {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), code);
    }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        if (res != RESULT_OK || d == null) return;
        Uri u = d.getData();
        if (req == OPEN) new Thread(() -> upload(u)).start();
        else new Thread(() -> download(u, pendingName)).start();
    }

    void upload(Uri u) {
        try {
            String name = null; long size = -1;
            try (Cursor c = getContentResolver().query(u, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    name = c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME));
                    size = c.getLong(c.getColumnIndexOrThrow(OpenableColumns.SIZE));
                }
            }
            int n = (int) Math.max(1, (size + PART - 1) / PART);
            if (name.contains("|")) name = name.replace('|', '_');
            try (InputStream in = new BufferedInputStream(getContentResolver().openInputStream(u), 1 << 20)) {
                for (int i = 1; i <= n; i++) {
                    File part = new File(getCacheDir(), name + ".part" + i);
                    long left = PART; byte[] buf = new byte[1 << 20];
                    try (OutputStream out = new FileOutputStream(part)) {
                        int r;
                        while (left > 0 && (r = in.read(buf, 0, (int) Math.min(buf.length, left))) > 0) { out.write(buf, 0, r); left -= r; }
                    }
                    say("Parte " + i + "/" + n + "...");
                    TdApi.InputMessageDocument m = new TdApi.InputMessageDocument();
                    m.document = new TdApi.InputFileLocal(part.getPath());
                    m.caption = new TdApi.FormattedText(name + "|" + i + "|" + n, new TdApi.TextEntity[0]);
                    TdApi.SendMessage s = new TdApi.SendMessage();
                    s.chatId = me; s.inputMessageContent = m;
                    long tmp = ((TdApi.Message) call(s)).id;
                    CountDownLatch c = new CountDownLatch(1);
                    sends.put(tmp, c);
                    c.await();
                    part.delete();
                    String e = sendErr.remove(tmp);
                    if (e != null) throw new IOException(e);
                }
            }
            say("Enviado: " + name + " (" + n + " partes)");
        } catch (Exception e) { say("Erro: " + e.getMessage()); }
    }

    // ---------- listar / baixar ----------
    static String[] parse(String cap) {
        String[] p = cap.split("\\|");
        if (p.length < 3) return null;
        try { Integer.parseInt(p[p.length - 1]); Integer.parseInt(p[p.length - 2]); } catch (NumberFormatException e) { return null; }
        return p;
    }

    void scan() throws Exception {
        found.clear(); totals.clear();
        long from = 0;
        do {
            TdApi.SearchChatMessages s = new TdApi.SearchChatMessages();
            s.chatId = me; s.query = ""; s.fromMessageId = from; s.limit = 100;
            s.filter = new TdApi.SearchMessagesFilterDocument();
            TdApi.FoundChatMessages r = (TdApi.FoundChatMessages) call(s);
            for (TdApi.Message m : r.messages) {
                if (!(m.content instanceof TdApi.MessageDocument)) continue;
                String[] p = parse(((TdApi.MessageDocument) m.content).caption.text);
                if (p == null) continue;
                int n = Integer.parseInt(p[p.length - 1]), i = Integer.parseInt(p[p.length - 2]);
                String name = ((TdApi.MessageDocument) m.content).caption.text;
                name = name.substring(0, name.lastIndexOf('|', name.lastIndexOf('|') - 1));
                found.computeIfAbsent(name, k -> new TreeMap<>()).put(i, m);
                totals.put(name, n);
            }
            from = r.nextFromMessageId;
        } while (from != 0);
    }

    void list() {
        new Thread(() -> {
            try {
                say("Buscando...");
                scan();
                if (found.isEmpty()) { say("Nenhum arquivo guardado."); return; }
                String[] names = found.keySet().toArray(new String[0]);
                String[] labels = new String[names.length];
                for (int i = 0; i < names.length; i++) labels[i] = names[i] + " (" + found.get(names[i]).size() + "/" + totals.get(names[i]) + ")";
                runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("Toque para baixar")
                        .setItems(labels, (d, w) -> {
                            pendingName = names[w];
                            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                    .setType("*/*").putExtra(Intent.EXTRA_TITLE, names[w]), SAVE);
                        }).show());
                say("");
            } catch (Exception e) { say("Erro: " + e.getMessage()); }
        }).start();
    }

    void download(Uri dest, String name) {
        try {
            TreeMap<Integer, TdApi.Message> parts = found.get(name);
            int n = totals.get(name);
            if (parts.size() != n) throw new IOException("faltam partes (" + parts.size() + "/" + n + ")");
            try (OutputStream out = new BufferedOutputStream(getContentResolver().openOutputStream(dest), 1 << 20)) {
                for (int i = 1; i <= n; i++) {
                    say("Baixando parte " + i + "/" + n + "...");
                    TdApi.File f = ((TdApi.MessageDocument) parts.get(i).content).document.document;
                    TdApi.File r = (TdApi.File) call(new TdApi.DownloadFile(f.id, 32, 0, 0, true));
                    try (InputStream in = new FileInputStream(r.local.path)) {
                        byte[] buf = new byte[1 << 20]; int k;
                        while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
                    }
                    call(new TdApi.DeleteFile(f.id));
                }
            }
            say("Baixado: " + name);
        } catch (Exception e) { say("Erro: " + e.getMessage()); }
    }
}
