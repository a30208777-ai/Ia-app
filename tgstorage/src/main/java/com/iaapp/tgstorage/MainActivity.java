package com.iaapp.tgstorage;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.widget.*;
import java.io.*;
import java.util.*;

/** Login e envio/download manuais. O "disco" no app Arquivos é o TgProvider. */
public class MainActivity extends Activity implements Tg.Ui {
    static final int OPEN = 1, SAVE = 2;
    EditText apiId, apiHash, input;
    Button ok, up, ls;
    TextView status;
    String pendingName;
    TreeMap<String, Tg.Entry> found = new TreeMap<>();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        var prefs = Tg.prefs(this);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(32, 32, 32, 32);
        apiId = field(l, "api_id (my.telegram.org)", prefs.getString("id", ""), InputType.TYPE_CLASS_NUMBER);
        apiHash = field(l, "api_hash", prefs.getString("hash", ""), InputType.TYPE_CLASS_TEXT);
        input = field(l, "Telefone (+55...)", "", InputType.TYPE_CLASS_TEXT);
        ok = btn(l, "Entrar", v -> start());
        up = btn(l, "Enviar arquivo", v -> startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN));
        ls = btn(l, "Listar / Baixar", v -> list());
        up.setEnabled(false); ls.setEnabled(false);
        status = new TextView(this);
        l.addView(status);
        setContentView(new ScrollView(this) {{ addView(l); }});
        Tg.ui = this;
        Tg.ensure(this);
        Tg.replay();
    }

    @Override protected void onDestroy() { if (Tg.ui == this) Tg.ui = null; super.onDestroy(); }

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

    @Override public void status(String s) { runOnUiThread(() -> status.setText(s)); }
    @Override public void auth(String h) { runOnUiThread(() -> input.setHint(h)); }
    @Override public void ready() { runOnUiThread(() -> { up.setEnabled(true); ls.setEnabled(true); ok.setEnabled(false); }); }

    void start() {
        if (Tg.client == null) {
            Tg.prefs(this).edit().putString("id", apiId.getText().toString()).putString("hash", apiHash.getText().toString()).apply();
            Tg.ensure(this);
            Tg.say("Conectando...");
            return;
        }
        String t = input.getText().toString().trim();
        input.setText("");
        Tg.submit(t);
    }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        if (res != RESULT_OK || d == null) return;
        Uri u = d.getData();
        new Thread(() -> { if (req == OPEN) upload(u); else download(u); }).start();
    }

    void upload(Uri u) {
        File tmp = new File(getCacheDir(), "up_" + System.nanoTime());
        try {
            String name;
            try (Cursor c = getContentResolver().query(u, null, null, null, null)) {
                c.moveToFirst();
                name = c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME));
            }
            // shortcut: copia o arquivo inteiro p/ o cache antes de dividir; precisa de espaço livre igual ao tamanho dele
            try (InputStream in = getContentResolver().openInputStream(u); OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[1 << 20]; int k;
                while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
            }
            Tg.upload(tmp, name);
        } catch (Exception e) { Tg.say("Erro: " + e.getMessage()); } finally { tmp.delete(); }
    }

    void list() {
        new Thread(() -> {
            try {
                Tg.say("Buscando...");
                found = Tg.scan();
                if (found.isEmpty()) { Tg.say("Nenhum arquivo guardado."); return; }
                String[] names = found.keySet().toArray(new String[0]);
                String[] labels = new String[names.length];
                for (int i = 0; i < names.length; i++) labels[i] = names[i] + " (" + found.get(names[i]).parts.size() + "/" + found.get(names[i]).total + ")";
                runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("Toque para baixar")
                        .setItems(labels, (d, w) -> {
                            pendingName = names[w];
                            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                    .setType("*/*").putExtra(Intent.EXTRA_TITLE, names[w]), SAVE);
                        }).show());
                Tg.say("");
            } catch (Exception e) { Tg.say("Erro: " + e.getMessage()); }
        }).start();
    }

    void download(Uri dest) {
        try (OutputStream out = new BufferedOutputStream(getContentResolver().openOutputStream(dest), 1 << 20)) {
            Tg.download(found.get(pendingName), out);
            Tg.say("Baixado: " + pendingName);
        } catch (Exception e) { Tg.say("Erro: " + e.getMessage()); }
    }
}
