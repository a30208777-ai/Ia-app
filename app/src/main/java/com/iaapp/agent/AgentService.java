package com.iaapp.agent;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.*;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.os.Bundle;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.*;

public class AgentService extends AccessibilityService {
    static AgentService instance;
    static final String MODEL = "claude-sonnet-5-5";
    static final int MAX_STEPS = 40, MAX_DIM = 1024;
    final Handler ui = new Handler(Looper.getMainLooper());
    volatile boolean running;
    LinearLayout overlay;
    TextView status;
    float scale = 1f;

    @Override public void onServiceConnected() { instance = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {}
    @Override public void onInterrupt() { running = false; }
    @Override public boolean onUnbind(android.content.Intent i) { running = false; instance = null; return super.onUnbind(i); }

    void start(String key, String task) {
        if (running || key.isEmpty() || task.isEmpty()) return;
        running = true;
        showOverlay();
        new Thread(() -> {
            String end;
            try { end = loop(key, task); } catch (Exception e) { end = "Erro: " + e.getMessage(); }
            running = false;
            say(end);
            ui.postDelayed(this::hideOverlay, 6000);
        }).start();
    }

    // ---- overlay: status + stop button (needs no extra permission) ----
    void showOverlay() {
        ui.post(() -> {
            if (overlay != null) return;
            overlay = new LinearLayout(this);
            overlay.setBackgroundColor(0xCC000000);
            status = new TextView(this);
            status.setTextColor(Color.WHITE);
            status.setMaxWidth(600);
            Button stop = new Button(this);
            stop.setText("PARAR");
            stop.setOnClickListener(v -> running = false);
            overlay.addView(status);
            overlay.addView(stop);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                -2, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.END;
            getSystemService(WindowManager.class).addView(overlay, lp);
        });
    }
    void hideOverlay() {
        if (overlay != null && !running) { getSystemService(WindowManager.class).removeView(overlay); overlay = null; }
    }
    void say(String s) { ui.post(() -> { if (status != null) status.setText(s); }); }

    // ---- agent loop ----
    String loop(String key, String task) throws Exception {
        JSONArray tools = new JSONArray(TOOLS);
        JSONArray msgs = new JSONArray();
        performGlobalAction(GLOBAL_ACTION_HOME);
        Thread.sleep(1200);
        msgs.put(new JSONObject().put("role", "user").put("content", new JSONArray()
            .put(text("Tarefa: " + task)).put(shot())));
        for (int step = 0; step < MAX_STEPS && running; step++) {
            say("Pensando... (" + (step + 1) + ")");
            JSONObject resp = call(key, tools, msgs);
            JSONArray content = resp.getJSONArray("content");
            msgs.put(new JSONObject().put("role", "assistant").put("content", content));
            JSONArray results = new JSONArray();
            String finish = null;
            for (int i = 0; i < content.length(); i++) {
                JSONObject b = content.getJSONObject(i);
                if (!b.getString("type").equals("tool_use")) continue;
                JSONObject in = b.getJSONObject("input");
                String name = b.getString("name");
                if (name.equals("finish")) { finish = in.optString("message", "Concluído"); }
                say(name + " " + in.toString());
                String r = finish != null ? "ok" : act(name, in);
                JSONArray rc = new JSONArray().put(text(r));
                results.put(new JSONObject().put("type", "tool_result").put("tool_use_id", b.getString("id")).put("content", rc));
            }
            if (finish != null) return finish;
            if (results.length() == 0) return content.length() > 0 ? content.getJSONObject(0).optString("text", "Fim") : "Fim";
            Thread.sleep(1000);
            results.put(shot()); // fresh screen after the action
            stripOldImages(msgs);
            msgs.put(new JSONObject().put("role", "user").put("content", results));
        }
        return running ? "Limite de passos atingido" : "Parado";
    }

    // keep only the newest screenshot in history to bound request size
    void stripOldImages(JSONArray msgs) throws JSONException {
        for (int i = 0; i < msgs.length(); i++) {
            JSONObject m = msgs.getJSONObject(i);
            if (!m.getString("role").equals("user")) continue;
            JSONArray c = m.getJSONArray("content");
            for (int j = c.length() - 1; j >= 0; j--)
                if (c.getJSONObject(j).getString("type").equals("image")) c.remove(j);
        }
    }

    static JSONObject text(String s) throws JSONException { return new JSONObject().put("type", "text").put("text", s); }

    String act(String name, JSONObject in) throws Exception {
        switch (name) {
            case "tap": return gesture(in.getDouble("x"), in.getDouble("y"), in.getDouble("x"), in.getDouble("y"), 60);
            case "swipe": return gesture(in.getDouble("x1"), in.getDouble("y1"), in.getDouble("x2"), in.getDouble("y2"), 400);
            case "type_text": return type(in.getString("text"));
            case "key": {
                String k = in.getString("name");
                int a = k.equals("home") ? GLOBAL_ACTION_HOME : k.equals("recents") ? GLOBAL_ACTION_RECENTS : GLOBAL_ACTION_BACK;
                return performGlobalAction(a) ? "ok" : "falhou";
            }
            case "wait": Thread.sleep(2000); return "ok";
            default: return "ferramenta desconhecida";
        }
    }

    String gesture(double x1, double y1, double x2, double y2, long ms) throws Exception {
        Path p = new Path();
        p.moveTo((float) (x1 / scale), (float) (y1 / scale));
        if (x1 != x2 || y1 != y2) p.lineTo((float) (x2 / scale), (float) (y2 / scale));
        CountDownLatch done = new CountDownLatch(1);
        boolean[] ok = {false};
        boolean sent = dispatchGesture(new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(p, 0, ms)).build(),
            new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription g) { ok[0] = true; done.countDown(); }
                @Override public void onCancelled(GestureDescription g) { done.countDown(); }
            }, null);
        return sent && done.await(5, TimeUnit.SECONDS) && ok[0] ? "ok" : "gesto falhou";
    }

    String type(String s) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        String[] r = {"nenhum campo de texto focado; toque no campo antes"};
        ui.post(() -> {
            AccessibilityNodeInfo n = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (n != null) {
                CharSequence cur = n.isShowingHintText() ? null : n.getText();
                Bundle a = new Bundle();
                a.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, (cur == null ? "" : cur) + s);
                r[0] = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, a) ? "ok" : "falhou ao digitar";
            }
            done.countDown();
        });
        done.await(3, TimeUnit.SECONDS);
        return r[0];
    }

    // ---- screenshot -> JPEG base64 image block, scaled so the model's coords map back via `scale` ----
    JSONObject shot() throws Exception {
        ui.post(() -> { if (overlay != null) overlay.setVisibility(android.view.View.INVISIBLE); });
        Thread.sleep(250);
        Bitmap[] out = {null};
        CountDownLatch done = new CountDownLatch(1);
        takeScreenshot(0, Runnable::run, new TakeScreenshotCallback() {
            @Override public void onSuccess(ScreenshotResult r) {
                Bitmap hw = Bitmap.wrapHardwareBuffer(r.getHardwareBuffer(), r.getColorSpace());
                out[0] = hw.copy(Bitmap.Config.ARGB_8888, false);
                r.getHardwareBuffer().close();
                done.countDown();
            }
            @Override public void onFailure(int code) { done.countDown(); }
        });
        done.await(5, TimeUnit.SECONDS);
        ui.post(() -> { if (overlay != null) overlay.setVisibility(android.view.View.VISIBLE); });
        if (out[0] == null) throw new IOException("falha ao capturar a tela");
        Bitmap b = out[0];
        scale = Math.min(1f, (float) MAX_DIM / Math.max(b.getWidth(), b.getHeight()));
        Bitmap s = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * scale), Math.round(b.getHeight() * scale), true);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        s.compress(Bitmap.CompressFormat.JPEG, 70, bo);
        return new JSONObject().put("type", "image").put("source", new JSONObject()
            .put("type", "base64").put("media_type", "image/jpeg")
            .put("data", Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP)));
    }

    JSONObject call(String key, JSONArray tools, JSONArray msgs) throws Exception {
        JSONObject body = new JSONObject().put("model", MODEL).put("max_tokens", 1024)
            .put("system", "Você controla um celular Android. A cada passo recebe a captura da tela atual. Use as ferramentas para tocar, deslizar, digitar e navegar. Coordenadas são pixels da imagem recebida. Para digitar, primeiro toque no campo. Nunca faça compras, envie dinheiro ou apague dados sem a tarefa pedir explicitamente. Quando terminar, chame finish.")
            .put("tools", tools).put("messages", msgs);
        HttpURLConnection c = (HttpURLConnection) new URL("https://api.anthropic.com/v1/messages").openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(90000);
        c.setRequestProperty("x-api-key", key);
        c.setRequestProperty("anthropic-version", "2023-06-01");
        c.setRequestProperty("content-type", "application/json");
        c.getOutputStream().write(body.toString().getBytes("UTF-8"));
        InputStream is = c.getResponseCode() < 400 ? c.getInputStream() : c.getErrorStream();
        String s = new String(is.readAllBytes(), "UTF-8");
        if (c.getResponseCode() >= 400) throw new IOException("API " + c.getResponseCode() + ": " + s);
        return new JSONObject(s);
    }

    static final String TOOLS = "[" +
        "{\"name\":\"tap\",\"description\":\"Toca em (x,y) da imagem.\",\"input_schema\":{\"type\":\"object\",\"properties\":{\"x\":{\"type\":\"number\"},\"y\":{\"type\":\"number\"}},\"required\":[\"x\",\"y\"]}}," +
        "{\"name\":\"swipe\",\"description\":\"Desliza de (x1,y1) até (x2,y2), ex: rolar a tela.\",\"input_schema\":{\"type\":\"object\",\"properties\":{\"x1\":{\"type\":\"number\"},\"y1\":{\"type\":\"number\"},\"x2\":{\"type\":\"number\"},\"y2\":{\"type\":\"number\"}},\"required\":[\"x1\",\"y1\",\"x2\",\"y2\"]}}," +
        "{\"name\":\"type_text\",\"description\":\"Escreve texto no campo focado (acrescenta ao conteúdo).\",\"input_schema\":{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}},\"required\":[\"text\"]}}," +
        "{\"name\":\"key\",\"description\":\"Botão do sistema: back, home ou recents.\",\"input_schema\":{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\",\"enum\":[\"back\",\"home\",\"recents\"]}},\"required\":[\"name\"]}}," +
        "{\"name\":\"wait\",\"description\":\"Espera 2s a tela carregar.\",\"input_schema\":{\"type\":\"object\",\"properties\":{}}}," +
        "{\"name\":\"finish\",\"description\":\"Encerra a tarefa com um resumo.\",\"input_schema\":{\"type\":\"object\",\"properties\":{\"message\":{\"type\":\"string\"}},\"required\":[\"message\"]}}]";
}
