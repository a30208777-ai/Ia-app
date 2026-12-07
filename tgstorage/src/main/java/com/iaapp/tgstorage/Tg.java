package com.iaapp.tgstorage;

import android.content.Context;
import android.content.SharedPreferences;
import org.drinkless.tdlib.Client;
import org.drinkless.tdlib.TdApi;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Sessão TDLib única, compartilhada pela tela e pelo provedor de arquivos. */
final class Tg {
    static final long PART = 1024L * 1024 * 1024; // shortcut: limite do Telegram é 2 GB (4 GB Premium)

    interface Ui { void status(String s); void auth(String hint); void ready(); }

    static class Entry {
        final TreeMap<Integer, TdApi.Message> parts = new TreeMap<>();
        int total; long size; int date;
    }

    static volatile Ui ui;
    static Context ctx;
    static Client client;
    static long me;
    static volatile boolean ready;
    static String step = "", hint = "", last = "";
    static volatile String tag = ""; // prefixo do progresso, ex. "[3/120] "
    static final ConcurrentHashMap<Long, CountDownLatch> sends = new ConcurrentHashMap<>();
    static final ConcurrentHashMap<Long, String> sendErr = new ConcurrentHashMap<>();

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("tg", Context.MODE_PRIVATE); }

    static synchronized void ensure(Context c) {
        if (client != null) return;
        ctx = c.getApplicationContext();
        if (prefs(ctx).getString("id", "").isEmpty()) return;
        client = Client.create(Tg::onUpdate, null, null);
    }

    static void say(String s) { s = tag + s; last = s; Ui u = ui; if (u != null) u.status(s); }

    static void replay() {
        Ui u = ui;
        if (u == null) return;
        if (ready) u.ready(); else if (!step.isEmpty()) u.auth(hint);
        u.status(last);
    }

    static void auth(String s, String h) { step = s; hint = h; Ui u = ui; if (u != null) u.auth(h); say(h); }

    static void send(TdApi.Function<?> f) {
        client.send(f, r -> { if (r instanceof TdApi.Error) say("Erro: " + ((TdApi.Error) r).message); });
    }

    static void submit(String t) {
        if (step.equals("phone")) send(new TdApi.SetAuthenticationPhoneNumber(t, null));
        else if (step.equals("code")) send(new TdApi.CheckAuthenticationCode(t));
        else if (step.equals("pass")) send(new TdApi.CheckAuthenticationPassword(t));
    }

    static void onUpdate(TdApi.Object o) {
        if (o instanceof TdApi.UpdateAuthorizationState) {
            TdApi.AuthorizationState s = ((TdApi.UpdateAuthorizationState) o).authorizationState;
            if (s instanceof TdApi.AuthorizationStateWaitTdlibParameters) {
                TdApi.SetTdlibParameters p = new TdApi.SetTdlibParameters();
                p.databaseDirectory = new File(ctx.getFilesDir(), "td").getPath();
                p.filesDirectory = new File(ctx.getFilesDir(), "tdfiles").getPath();
                p.useMessageDatabase = true; p.useFileDatabase = true; p.useChatInfoDatabase = true;
                try { p.apiId = Integer.parseInt(prefs(ctx).getString("id", "0").trim()); } catch (NumberFormatException e) { say("api_id inválido"); }
                p.apiHash = prefs(ctx).getString("hash", "").trim();
                p.systemLanguageCode = "pt"; p.deviceModel = "Android"; p.systemVersion = "1"; p.applicationVersion = "1.0";
                send(p);
            } else if (s instanceof TdApi.AuthorizationStateWaitPhoneNumber) {
                auth("phone", "Digite o telefone (+55...) e toque em Entrar");
            } else if (s instanceof TdApi.AuthorizationStateWaitCode) {
                auth("code", "Digite o código recebido no Telegram e toque em Entrar");
            } else if (s instanceof TdApi.AuthorizationStateWaitPassword) {
                auth("pass", "Digite a senha da verificação em 2 etapas e toque em Entrar");
            } else if (s instanceof TdApi.AuthorizationStateReady) {
                client.send(new TdApi.GetMe(), r -> {
                    me = ((TdApi.User) r).id;
                    client.send(new TdApi.CreatePrivateChat(me, false), c -> {
                        ready = true; step = "";
                        Ui u = ui; if (u != null) u.ready();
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

    static void done(long id, String err) {
        if (err != null) sendErr.put(id, err);
        CountDownLatch c = sends.get(id);
        if (c != null) c.countDown();
    }

    /** Síncrono; nunca na thread de UI. */
    static TdApi.Object call(TdApi.Function<?> f) throws Exception {
        if (!ready) throw new IOException("Abra o app TG Storage e faça login primeiro");
        BlockingQueue<TdApi.Object> q = new ArrayBlockingQueue<>(1);
        client.send(f, q::add);
        TdApi.Object r = q.take();
        if (r instanceof TdApi.Error) throw new IOException(((TdApi.Error) r).message);
        return r;
    }

    static String[] split(String cap) { // "nome|i|n" -> {nome, i, n}
        int b = cap.lastIndexOf('|'), a = b < 0 ? -1 : cap.lastIndexOf('|', b - 1);
        if (a < 0) return null;
        try { Integer.parseInt(cap.substring(a + 1, b)); Integer.parseInt(cap.substring(b + 1)); }
        catch (NumberFormatException e) { return null; }
        return new String[]{cap.substring(0, a), cap.substring(a + 1, b), cap.substring(b + 1)};
    }

    static TreeMap<String, Entry> scan() throws Exception {
        TreeMap<String, Entry> out = new TreeMap<>();
        long from = 0;
        do {
            TdApi.SearchChatMessages s = new TdApi.SearchChatMessages();
            s.chatId = me; s.query = ""; s.fromMessageId = from; s.limit = 100;
            s.filter = new TdApi.SearchMessagesFilterDocument();
            TdApi.FoundChatMessages r = (TdApi.FoundChatMessages) call(s);
            for (TdApi.Message m : r.messages) {
                if (!(m.content instanceof TdApi.MessageDocument)) continue;
                TdApi.MessageDocument d = (TdApi.MessageDocument) m.content;
                String[] p = split(d.caption.text);
                if (p == null) continue;
                Entry e = out.computeIfAbsent(p[0], k -> new Entry());
                if (e.parts.put(Integer.parseInt(p[1]), m) == null) e.size += d.document.document.size;
                e.total = Integer.parseInt(p[2]);
                e.date = Math.max(e.date, m.date);
            }
            from = r.nextFromMessageId;
        } while (from != 0);
        return out;
    }

    static void upload(File f, String name) throws Exception {
        name = name.replace('|', '_');
        long size = f.length();
        int n = (int) Math.max(1, (size + PART - 1) / PART);
        try (InputStream in = new BufferedInputStream(new FileInputStream(f), 1 << 20)) {
            for (int i = 1; i <= n; i++) {
                File part = new File(ctx.getCacheDir(), name + ".part" + i);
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
                sends.remove(tmp);
                part.delete();
                String e = sendErr.remove(tmp);
                if (e != null) throw new IOException(e);
            }
        }
        say("Enviado: " + name + " (" + n + " partes)");
    }

    static void download(Entry e, OutputStream out) throws Exception {
        if (e.parts.size() != e.total) throw new IOException("faltam partes (" + e.parts.size() + "/" + e.total + ")");
        for (int i = 1; i <= e.total; i++) {
            say("Baixando parte " + i + "/" + e.total + "...");
            TdApi.File f = ((TdApi.MessageDocument) e.parts.get(i).content).document.document;
            TdApi.File r = (TdApi.File) call(new TdApi.DownloadFile(f.id, 32, 0, 0, true));
            try (InputStream in = new FileInputStream(r.local.path)) {
                byte[] buf = new byte[1 << 20]; int k;
                while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
            }
            call(new TdApi.DeleteFile(f.id));
        }
    }

    static void delete(Entry e) throws Exception {
        long[] ids = new long[e.parts.size()]; int i = 0;
        for (TdApi.Message m : e.parts.values()) ids[i++] = m.id;
        call(new TdApi.DeleteMessages(me, ids, true));
    }
}
