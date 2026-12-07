package com.iaapp.tgstorage;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.media.MediaScannerConnection;
import android.os.Environment;
import android.provider.Settings;
import android.view.WindowManager;
import android.provider.DocumentsContract;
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
    Button ok, up, ls, phone;
    TextView status;
    List<String> pending = new ArrayList<>();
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
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), OPEN));
        ls = btn(l, "Listar / Baixar", v -> list());
        phone = btn(l, "Enviar celular", v -> phoneBackup());
        btn(l, "Instalar app (Play Store)", v -> playInstall());
        up.setEnabled(false); ls.setEnabled(false); phone.setEnabled(false);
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
    @Override public void ready() { runOnUiThread(() -> { up.setEnabled(true); ls.setEnabled(true); phone.setEnabled(true); ok.setEnabled(false); }); }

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
        List<Uri> us = new ArrayList<>();
        if (d.getClipData() != null) for (int i = 0; i < d.getClipData().getItemCount(); i++) us.add(d.getClipData().getItemAt(i).getUri());
        else us.add(d.getData());
        new Thread(() -> {
            if (req == OPEN) for (Uri u : us) upload(u);
            else download(us.get(0));
        }).start();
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
                boolean[] sel = new boolean[names.length];
                runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("Escolha para baixar")
                        .setMultiChoiceItems(labels, sel, (d, w, on) -> sel[w] = on)
                        .setPositiveButton("Baixar", (d, w) -> {
                            pending.clear();
                            for (int k = 0; k < names.length; k++) if (sel[k]) pending.add(names[k]);
                            if (!pending.isEmpty()) startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), SAVE);
                        }).show());
                Tg.say("");
            } catch (Exception e) { Tg.say("Erro: " + e.getMessage()); }
        }).start();
    }

    void download(Uri tree) {
        Uri dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        for (String name : pending) {
            try {
                Uri dest = DocumentsContract.createDocument(getContentResolver(), dir, "application/octet-stream", name);
                try (OutputStream out = new BufferedOutputStream(getContentResolver().openOutputStream(dest), 1 << 20)) {
                    Tg.download(found.get(name), out);
                }
                Tg.say("Baixado: " + name);
            } catch (Exception e) { Tg.say("Erro em " + name + ": " + e.getMessage()); return; }
        }
        Tg.say("Baixados: " + pending.size() + " arquivo(s)");
    }

    // ---------- enviar celular ----------
    // /proc, /sys e /dev têm arquivos infinitos/falsos; /mnt repete o armazenamento; links simbólicos geram duplicatas e ciclos.
    static final Set<String> SKIP = Set.of("/proc", "/sys", "/dev", "/mnt");

    static boolean isLink(File f) {
        try { return java.nio.file.Files.isSymbolicLink(f.toPath()); }
        catch (java.nio.file.InvalidPathException e) { return true; } // nome ilegível: pula em vez de derrubar a varredura
    }

    static void walk(File dir, String ext, List<File> out) {
        File[] fs = dir.listFiles();
        if (fs == null) return; // sem root, a maior parte do / não é legível
        for (File f : fs) {
            String p = f.getPath();
            if (f.getName().startsWith(".") || SKIP.contains(p) || p.equals(ext + "/Android") || isLink(f)) continue;
            if (f.isDirectory()) walk(f, ext, out); else if (f.isFile() && f.canRead() && f.length() > 0) out.add(f);
        }
    }

    void phoneBackup() {
        if (!Environment.isExternalStorageManager()) {
            Tg.say("Permita \"acesso a todos os arquivos\" para este app e toque em Enviar celular de novo.");
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
            return;
        }
        new Thread(() -> {
            String ext = Environment.getExternalStorageDirectory().getPath();
            // O / em si não é listável sem root; parte das pastas legíveis conhecidas.
            List<String> roots = new ArrayList<>(List.of(ext, "/system", "/system_ext", "/vendor", "/product", "/odm"));
            File[] st = new File("/storage").listFiles();
            if (st != null) for (File f : st) if (!f.getName().equals("emulated") && !f.getName().equals("self") && !isLink(f)) roots.add(f.getPath());
            List<File> files = new ArrayList<>();
            StringBuilder sb = new StringBuilder();
            long total = 0;
            for (String r : roots) {
                List<File> l = new ArrayList<>();
                walk(new File(r), ext, l);
                files.addAll(l);
                for (File f : l) total += f.length();
                if (new File(r).exists()) sb.append(r).append(": ").append(l.size()).append("\n");
            }
            if (files.isEmpty()) {
                runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("Nenhum arquivo legível")
                        .setMessage(sb + "\nConfira se \"acesso a todos os arquivos\" está ativo para o TG Storage.")
                        .setPositiveButton("OK", null).show());
                return;
            }
            String msg = sb + "\n" + files.size() + " arquivos, " + String.format("%.1f", total / 1e9) + " GB. Enviar para o Telegram?";
            runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("Enviar celular").setMessage(msg)
                    .setPositiveButton("Enviar", (d, w) -> new Thread(() -> backup(ext, files)).start())
                    .setNegativeButton("Cancelar", null).show());
        }).start();
    }

    void backup(String ext, List<File> files) {
        runOnUiThread(() -> getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)); // shortcut: sem serviço em 1º plano; manter o app aberto
        List<File> done = new ArrayList<>();
        try {
            TreeMap<String, Tg.Entry> have = Tg.scan();
            for (int i = 0; i < files.size(); i++) {
                File f = files.get(i);
                String p = f.getPath(); // arquivos do armazenamento interno mantêm o nome antigo (relativo a ele)
                String name = (p.startsWith(ext + "/") ? p.substring(ext.length() + 1) : p.substring(1)).replace("/", "__").replace('|', '_');
                Tg.Entry e = have.get(name);
                Tg.tag = "[" + (i + 1) + "/" + files.size() + "] ";
                if (e == null || e.size != f.length() || e.parts.size() != e.total) Tg.upload(f, name);
                done.add(f);
            }
            Tg.tag = "";
            showRemove(done);
        } catch (Exception e) {
            Tg.tag = "";
            Tg.say("Erro: " + e.getMessage() + " (" + done.size() + " enviados; toque em Enviar celular para continuar)");
        } finally { runOnUiThread(() -> getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)); }
    }

    void showRemove(List<File> done) {
        String[] labels = new String[done.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = done.get(i).getPath();
        runOnUiThread(() -> {
            LinearLayout l = new LinearLayout(this);
            l.setOrientation(LinearLayout.VERTICAL);
            l.setPadding(16, 16, 16, 16);
            TextView t = new TextView(this);
            t.setText("Enviado! Se você quiser pode remover:");
            l.addView(t);
            ListView lv = new ListView(this);
            lv.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
            lv.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_multiple_choice, labels));
            l.addView(lv, new LinearLayout.LayoutParams(-1, 0, 1f));
            btn(l, "Marcar todos", v -> { for (int i = 0; i < labels.length; i++) lv.setItemChecked(i, true); });
            btn(l, "Deletar marcados", v -> {
                List<File> del = new ArrayList<>();
                for (int i = 0; i < labels.length; i++) if (lv.isItemChecked(i)) del.add(done.get(i));
                if (del.isEmpty()) return;
                new AlertDialog.Builder(this).setTitle("Deletar " + del.size() + " arquivo(s) do celular?")
                        .setMessage("Eles continuam no Telegram, mas isso não pode ser desfeito no celular.")
                        .setPositiveButton("Deletar", (d, w) -> {
                            List<String> gone = new ArrayList<>();
                            for (File f : del) if (f.delete()) gone.add(f.getPath());
                            MediaScannerConnection.scanFile(this, gone.toArray(new String[0]), null, null);
                            Toast.makeText(this, gone.size() + " apagados", Toast.LENGTH_LONG).show();
                            recreate();
                        }).setNegativeButton("Cancelar", null).show();
            });
            btn(l, "Voltar", v -> recreate());
            setContentView(l);
        });
    }

    // A Play Store é quem instala (e só baixa os splits do aparelho); um app comum não instala sozinho.
    void playInstall() {
        EditText e = new EditText(this);
        e.setHint("Nome do app ou pacote (ex.: org.telegram.messenger)"); e.setSingleLine();
        new AlertDialog.Builder(this).setTitle("Instalar pela Play Store").setView(e)
                .setPositiveButton("Abrir", (d, w) -> {
                    String q = e.getText().toString().trim();
                    if (q.isEmpty()) return;
                    boolean pkg = q.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+");
                    String path = pkg ? "details?id=" + q : "search?q=" + Uri.encode(q) + "&c=apps";
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://" + path)).setPackage("com.android.vending"));
                    } catch (ActivityNotFoundException x) {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/" + path)));
                    }
                }).setNegativeButton("Cancelar", null).show();
    }
}
