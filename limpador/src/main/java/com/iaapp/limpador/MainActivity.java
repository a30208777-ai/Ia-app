package com.iaapp.limpador;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Mesmas regras do limpador.py: só lista até o usuário tocar em "Apagar". */
public class MainActivity extends Activity {
    static final Set<String> EXT = new HashSet<>(Arrays.asList(
        ".tmp", ".temp", ".bak", ".old", ".swp", ".swo", ".log", ".crdownload", ".part", ".pyc"));
    static final Set<String> NOMES = new HashSet<>(Arrays.asList(".ds_store", "thumbs.db", "desktop.ini"));
    static final Set<String> PASTAS = new HashSet<>(Arrays.asList(
        "__pycache__", ".cache", ".thumbnails", ".pytest_cache", "lost+found"));
    static final long DIAS7 = 7L * 24 * 3600 * 1000;

    final List<File> lixo = new ArrayList<>();
    TextView saida;
    Button apagar;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(32, 48, 32, 32);
        Button analisar = new Button(this);
        analisar.setText("Analisar");
        apagar = new Button(this);
        apagar.setText("Apagar tudo da lista");
        apagar.setEnabled(false);
        saida = new TextView(this);
        saida.setText("Toque em Analisar. Nada é apagado antes de você tocar em Apagar.");
        ScrollView sv = new ScrollView(this);
        sv.addView(saida);
        l.addView(analisar); l.addView(apagar); l.addView(sv);
        setContentView(l);
        analisar.setOnClickListener(v -> analisar());
        apagar.setOnClickListener(v -> apagar());
    }

    void analisar() {
        if (!Environment.isExternalStorageManager()) {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + getPackageName())));
            saida.setText("Conceda \"Acesso a todos os arquivos\" e toque em Analisar de novo.");
            return;
        }
        saida.setText("Analisando…");
        new Thread(() -> {
            lixo.clear();
            long[] total = {0};
            varrer(Environment.getExternalStorageDirectory(), total);
            StringBuilder sb = new StringBuilder();
            for (File f : lixo) sb.append(f).append('\n');
            String r = String.format(Locale.US, "%d itens, %.1f MB liberáveis\n\n%s",
                lixo.size(), total[0] / 1048576.0, sb);
            runOnUiThread(() -> { saida.setText(r); apagar.setEnabled(!lixo.isEmpty()); });
        }).start();
    }

    void varrer(File dir, long[] total) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        long limite = System.currentTimeMillis() - DIAS7;
        for (File f : fs) {
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (Files.isSymbolicLink(f.toPath())) continue;
            if (f.isDirectory()) {
                if (PASTAS.contains(n)) { lixo.add(f); total[0] += tamanho(f); }
                else varrer(f, total);
            } else {
                int i = n.lastIndexOf('.');
                boolean velho = f.lastModified() < limite;
                if (NOMES.contains(n) || (velho && (f.length() == 0 || (i >= 0 && EXT.contains(n.substring(i)))))) {
                    lixo.add(f); total[0] += f.length();
                }
            }
        }
    }

    long tamanho(File f) {
        if (f.isFile()) return f.length();
        long t = 0;
        File[] fs = f.listFiles();
        if (fs != null) for (File x : fs) t += tamanho(x);
        return t;
    }

    void apagar() {
        apagar.setEnabled(false);
        new Thread(() -> {
            int ok = 0;
            for (File f : lixo) { apagarRec(f); if (!f.exists()) ok++; }
            int n = ok, falhas = lixo.size() - ok;
            lixo.clear();
            runOnUiThread(() -> saida.setText(n + " itens apagados, " + falhas + " falharam."));
        }).start();
    }

    void apagarRec(File f) {
        File[] fs = f.isDirectory() && !Files.isSymbolicLink(f.toPath()) ? f.listFiles() : null;
        if (fs != null) for (File x : fs) apagarRec(x);
        f.delete();
    }
}
