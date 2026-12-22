package at.agar.fixkosten;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Automatische Sicherung: eine Datei pro Tag in einem Ordner, den der Nutzer selbst auswählt. */
final class Backup {

    static final String MIME = "application/json";
    private static final String PREFIX = "Organizer-Sicherung-";
    private static final int KEEP = 14;
    private static final int MAX = 32 * 1024 * 1024;

    private Backup() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("backup", Context.MODE_PRIVATE);
    }

    static String fileName() {
        return PREFIX + new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()) + ".json";
    }

    static Uri folder(Context c) {
        String s = prefs(c).getString("folder", "");
        return s.isEmpty() ? null : Uri.parse(s);
    }

    static void setFolder(Context c, Uri tree) {
        ContentResolver cr = c.getContentResolver();
        int rw = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        Uri old = folder(c);
        if (old != null && !old.equals(tree)) {
            try { cr.releasePersistableUriPermission(old, rw); } catch (Exception ignored) { }
        }
        if (tree == null) {
            prefs(c).edit().clear().apply();
            return;
        }
        cr.takePersistableUriPermission(tree, rw);
        prefs(c).edit().putString("folder", tree.toString()).putInt("hash", 0).putLong("last", 0).putString("error", "").apply();
    }

    static String info(Context c) {
        JSONObject o = new JSONObject();
        try {
            Uri f = folder(c);
            String name = "";
            if (f != null) {
                name = DocumentsContract.getTreeDocumentId(f);
                name = name.substring(name.lastIndexOf(':') + 1);
                name = name.substring(name.lastIndexOf('/') + 1);
                if (name.isEmpty()) name = "Ordner";
            }
            o.put("on", f != null);
            o.put("folder", name);
            o.put("last", prefs(c).getLong("last", 0));
            o.put("error", prefs(c).getString("error", ""));
        } catch (Exception ignored) { }
        return o.toString();
    }

    /** Nur sichern, wenn es eigene Einträge gibt. Sonst würden leere oder Beispieldaten eine gute Sicherung ersetzen. */
    static boolean worthSaving(String json) {
        try {
            return new JSONObject(json).optBoolean("own", false);
        } catch (Exception e) {
            return false;
        }
    }

    /** Schreibt die Sicherung von heute. Gibt "" bei Erfolg zurück, sonst eine Meldung. */
    static synchronized String run(Context c, String json, boolean force) {
        Uri tree = folder(c);
        if (tree == null) return "Kein Ordner gewählt";
        if (!worthSaving(json)) return "Es gibt noch keine eigenen Einträge zum Sichern";
        if (!force && prefs(c).getInt("hash", 0) == json.hashCode()) return "";
        try {
            String name = fileName();
            Uri target = null;
            for (String[] f : list(c, tree)) if (f[1].equals(name)) target = doc(tree, f[0]);
            if (target == null) {
                Uri dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
                target = DocumentsContract.createDocument(c.getContentResolver(), dir, MIME, name);
            }
            if (target == null) throw new IOException("Datei konnte nicht angelegt werden");
            write(c, target, json);
            prefs(c).edit().putInt("hash", json.hashCode()).putLong("last", System.currentTimeMillis()).putString("error", "").apply();
            prune(c, tree);
            return "";
        } catch (Exception e) {
            String m = "Der Sicherungsordner ist nicht erreichbar. Bitte neu auswählen.";
            prefs(c).edit().putString("error", m).apply();
            return m;
        }
    }

    /** Neueste Sicherung im Ordner: {Name, Inhalt} oder null. */
    static String[] newest(Context c) {
        Uri tree = folder(c);
        if (tree == null) return null;
        try {
            List<String[]> all = list(c, tree);
            if (all.isEmpty()) return null;
            String[] f = all.get(0);
            return new String[]{f[1], read(c, doc(tree, f[0]))};
        } catch (Exception e) {
            return null;
        }
    }

    private static Uri doc(Uri tree, String id) {
        return DocumentsContract.buildDocumentUriUsingTree(tree, id);
    }

    /** Alle Sicherungsdateien {id, Name}, neueste zuerst. */
    private static List<String[]> list(Context c, Uri tree) throws IOException {
        List<String[]> out = new ArrayList<>();
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME};
        try (Cursor q = c.getContentResolver().query(kids, cols, null, null, null)) {
            if (q == null) throw new IOException("Ordner nicht lesbar");
            while (q.moveToNext()) {
                String n = q.getString(1);
                if (n != null && n.startsWith(PREFIX) && n.endsWith(".json")) out.add(new String[]{q.getString(0), n});
            }
        }
        Collections.sort(out, (a, b) -> b[1].compareTo(a[1]));
        return out;
    }

    private static void prune(Context c, Uri tree) {
        try {
            List<String[]> all = list(c, tree);
            for (int i = KEEP; i < all.size(); i++) {
                DocumentsContract.deleteDocument(c.getContentResolver(), doc(tree, all.get(i)[0]));
            }
        } catch (Exception ignored) { }
    }

    static void write(Context c, Uri u, String text) throws IOException {
        try (OutputStream out = c.getContentResolver().openOutputStream(u, "wt")) {
            if (out == null) throw new IOException("Datei nicht beschreibbar");
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    static String read(Context c, Uri u) throws IOException {
        try (InputStream in = c.getContentResolver().openInputStream(u)) {
            if (in == null) throw new IOException("Datei nicht lesbar");
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                b.write(buf, 0, n);
                if (b.size() > MAX) throw new IOException("Datei ist zu groß");
            }
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
