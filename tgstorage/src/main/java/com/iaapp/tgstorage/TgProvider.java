package com.iaapp.tgstorage;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.*;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import java.io.*;
import java.util.TreeMap;

/** Mostra o Telegram como um "disco" no app Arquivos. A capacidade é só o número exibido; o limite real é o do Telegram. */
public class TgProvider extends DocumentsProvider {
    static final String ROOT = "root";
    static final long FAKE = 999_000_000_000_000_000L; // 999 PB
    static final String[] ROOT_COLS = {Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_TITLE,
            Root.COLUMN_DOCUMENT_ID, Root.COLUMN_CAPACITY_BYTES, Root.COLUMN_AVAILABLE_BYTES};
    static final String[] DOC_COLS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_LAST_MODIFIED};
    Handler io;

    @Override public boolean onCreate() {
        Tg.ensure(getContext());
        HandlerThread t = new HandlerThread("tgclose"); t.start();
        io = new Handler(t.getLooper());
        return true;
    }

    @Override public Cursor queryRoots(String[] p) {
        MatrixCursor c = new MatrixCursor(p != null ? p : ROOT_COLS);
        c.newRow().add(Root.COLUMN_ROOT_ID, "tg").add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE)
                .add(Root.COLUMN_ICON, android.R.drawable.ic_menu_save).add(Root.COLUMN_TITLE, "Telegram 999 PB")
                .add(Root.COLUMN_DOCUMENT_ID, ROOT).add(Root.COLUMN_CAPACITY_BYTES, FAKE).add(Root.COLUMN_AVAILABLE_BYTES, FAKE);
        return c;
    }

    void dir(MatrixCursor c) {
        c.newRow().add(Document.COLUMN_DOCUMENT_ID, ROOT).add(Document.COLUMN_DISPLAY_NAME, "Telegram")
                .add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR).add(Document.COLUMN_FLAGS, Document.FLAG_DIR_SUPPORTS_CREATE);
    }

    void file(MatrixCursor c, String name, Tg.Entry e) {
        c.newRow().add(Document.COLUMN_DOCUMENT_ID, name).add(Document.COLUMN_DISPLAY_NAME, name).add(Document.COLUMN_SIZE, e.size)
                .add(Document.COLUMN_MIME_TYPE, "application/octet-stream")
                .add(Document.COLUMN_FLAGS, Document.FLAG_SUPPORTS_DELETE).add(Document.COLUMN_LAST_MODIFIED, e.date * 1000L);
    }

    @Override public Cursor queryDocument(String id, String[] p) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(p != null ? p : DOC_COLS);
        if (id.equals(ROOT)) { dir(c); return c; }
        Tg.Entry e = entry(id);
        file(c, id, e);
        return c;
    }

    @Override public Cursor queryChildDocuments(String parent, String[] p, String sort) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(p != null ? p : DOC_COLS);
        try { for (var en : Tg.scan().entrySet()) file(c, en.getKey(), en.getValue()); }
        catch (Exception e) { throw new FileNotFoundException(e.getMessage()); }
        return c;
    }

    Tg.Entry entry(String name) throws FileNotFoundException {
        try {
            Tg.Entry e = Tg.scan().get(name);
            if (e == null) throw new FileNotFoundException(name);
            return e;
        } catch (FileNotFoundException e) { throw e; } catch (Exception e) { throw new FileNotFoundException(e.getMessage()); }
    }

    @Override public String createDocument(String parent, String mime, String name) {
        return name.replace('|', '_').replace('/', '_'); // o envio acontece quando o arquivo é fechado
    }

    @Override public void deleteDocument(String id) throws FileNotFoundException {
        try { Tg.delete(entry(id)); } catch (FileNotFoundException e) { throw e; } catch (Exception e) { throw new FileNotFoundException(e.getMessage()); }
    }

    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal sig) throws FileNotFoundException {
        File f = new File(getContext().getCacheDir(), "doc_" + System.nanoTime());
        try {
            if ((ParcelFileDescriptor.parseMode(mode) & ParcelFileDescriptor.MODE_WRITE_ONLY) != 0) {
                try { entry(id); throw new FileNotFoundException(id + " já existe"); } catch (FileNotFoundException e) {
                    if (e.getMessage().endsWith("já existe")) throw e;
                }
                return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_WRITE_ONLY, io, err -> {
                    try { if (err == null) Tg.upload(f, id); else Tg.say("Erro: " + err.getMessage()); }
                    catch (Exception e) { Tg.say("Erro: " + e.getMessage()); }
                    finally { f.delete(); }
                });
            }
            // shortcut: baixa o arquivo inteiro antes de abrir; precisa de espaço livre igual ao tamanho do arquivo
            try (OutputStream out = new FileOutputStream(f)) { Tg.download(entry(id), out); }
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY, io, err -> f.delete());
        } catch (FileNotFoundException e) { f.delete(); throw e; } catch (Exception e) { f.delete(); throw new FileNotFoundException(e.getMessage()); }
    }
}
