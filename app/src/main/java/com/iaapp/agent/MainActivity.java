package com.iaapp.agent;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.widget.*;

public class MainActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        SharedPreferences p = getSharedPreferences("p", MODE_PRIVATE);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(40, 60, 40, 40);
        TextView t = new TextView(this);
        t.setText("1) Ative \"IA Controle\" em Acessibilidade.\n2) Cole sua chave da API Anthropic.\n3) Descreva a tarefa e toque em Iniciar.");
        EditText key = new EditText(this);
        key.setHint("Chave da API (sk-ant-...)");
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setText(p.getString("key", ""));
        EditText task = new EditText(this);
        task.setHint("Tarefa (ex: abra o Chrome e pesquise receita de bolo)");
        task.setText(p.getString("task", ""));
        Button acc = new Button(this);
        acc.setText("Abrir Acessibilidade");
        acc.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        Button go = new Button(this);
        go.setText("Iniciar");
        go.setOnClickListener(v -> {
            p.edit().putString("key", key.getText().toString().trim()).putString("task", task.getText().toString()).apply();
            if (AgentService.instance == null) {
                Toast.makeText(this, "Ative o serviço em Acessibilidade primeiro", Toast.LENGTH_LONG).show();
                return;
            }
            AgentService.instance.start(key.getText().toString().trim(), task.getText().toString());
        });
        for (android.view.View v : new android.view.View[]{t, key, task, acc, go}) l.addView(v);
        setContentView(l);
    }
}
