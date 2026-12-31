package com.cardvaluetracker.app;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Fetches a newer page from the project's GitHub repository. Plain Java, so it can be tested without a phone. */
final class Updater {
    static final int NOTHING = 0, NEW_PAGE = 1, NEEDS_APP = 2;

    /** @param have version of the page in use, @param skip a version that failed to start, @param shell version of this app */
    static int check(String base, File dir, int have, int skip, int shell) throws Exception {
        String info = new String(get(base + "version.json", 5000), "UTF-8");
        int page = number(info, "page");
        if (page <= have || page == skip) return NOTHING;
        if (number(info, "needsApp") > shell) return NEEDS_APP;
        Matcher m = Pattern.compile("\"sha256\"\\s*:\\s*\"([0-9a-f]{64})\"").matcher(info);
        if (!m.find()) throw new IOException("no checksum");
        byte[] html = get(base + "index.html", 8000000);
        if (!hex(MessageDigest.getInstance("SHA-256").digest(html)).equals(m.group(1))) throw new IOException("incomplete download");
        File part = new File(dir, "page.part");
        FileOutputStream o = new FileOutputStream(part);
        try { o.write(html); o.getFD().sync(); } finally { o.close(); }
        File done = new File(dir, "page-" + page + ".html");
        if (!part.renameTo(done)) throw new IOException("could not save");
        File[] all = dir.listFiles();
        if (all != null) for (File f : all) { int v = version(f); if (v > 0 && v != page && v != have) f.delete(); }
        return NEW_PAGE;
    }

    /** Newest downloaded page that beats the built-in one, or null. */
    static File newest(File dir, int builtIn, int skip) {
        File best = null;
        File[] all = dir.listFiles();
        if (all != null) for (File f : all) { int v = version(f); if (v > builtIn && v != skip && (best == null || v > version(best))) best = f; }
        return best;
    }

    static int version(File f) {
        Matcher m = Pattern.compile("page-(\\d{1,9})\\.html").matcher(f.getName());
        return m.matches() ? Integer.parseInt(m.group(1)) : 0;
    }

    private static int number(String json, String key) throws IOException {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(\\d{1,9})").matcher(json);
        if (!m.find()) throw new IOException("no " + key);
        return Integer.parseInt(m.group(1));
    }

    private static byte[] get(String url, int max) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            c.setUseCaches(false);
            if (c.getResponseCode() != 200) throw new IOException("status " + c.getResponseCode());
            InputStream in = c.getInputStream();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) { b.write(buf, 0, n); if (b.size() > max) throw new IOException("too big"); }
            return b.toByteArray();
        } finally { c.disconnect(); }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }
}
