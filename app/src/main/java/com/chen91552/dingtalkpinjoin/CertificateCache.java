package com.chen91552.dingtalkpinjoin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class CertificateCache {

    private static final int VERSION = 1;
    private static final String DIRECTORY_NAME = "certificate_cache";
    private static final SimpleDateFormat DATE_FORMAT =
            new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault());

    private CertificateCache() {}

    static Session open(String cid, JSONArray certificates) {
        return new Session(cid, certificates);
    }

    static final class Entry {
        final long certificateId;
        final String date;
        final String treeName;
        final boolean claimed;

        Entry(long certificateId, String date, String treeName, boolean claimed) {
            this.certificateId = certificateId;
            this.date = date;
            this.treeName = treeName;
            this.claimed = claimed;
        }
    }

    static final class Session {
        private final String cid;
        private final File file;
        private final JSONObject root;
        private final JSONObject cachedDates;
        private final Map<String, List<Long>> currentIdsByDate =
                new LinkedHashMap<>();
        private final Map<Long, Entry> cachedEntries = new HashMap<>();
        private int cachedDateCount;
        private int savedDateCount;
        private int savedCertificateCount;

        Session(String cid, JSONArray certificates) {
            this.cid = cid;
            File dataDir = FileLogger.getDataDir();
            File cacheDir = dataDir == null
                    ? null : new File(dataDir, DIRECTORY_NAME);
            if (cacheDir != null && !cacheDir.exists()) cacheDir.mkdirs();
            file = cacheDir == null ? null
                    : new File(cacheDir, safeName(cid) + ".json");
            root = readRoot(file, cid);
            JSONObject dates = root.optJSONObject("dates");
            if (dates == null) {
                dates = new JSONObject();
                try {
                    root.put("dates", dates);
                } catch (Throwable ignored) {}
            }
            cachedDates = dates;
            indexCurrentCertificates(certificates);
            loadValidHistoricalDates();
        }

        Entry get(long certificateId) {
            return cachedEntries.get(certificateId);
        }

        int cachedDateCount() {
            return cachedDateCount;
        }

        int cachedCertificateCount() {
            return cachedEntries.size();
        }

        int savedDateCount() {
            return savedDateCount;
        }

        int savedCertificateCount() {
            return savedCertificateCount;
        }

        synchronized boolean saveDate(String date, List<Entry> entries) {
            if (file == null || date == null || entries == null
                    || entries.isEmpty() || isToday(date)) {
                return false;
            }
            List<Long> expectedIds = currentIdsByDate.get(date);
            if (expectedIds == null || expectedIds.size() != entries.size()) {
                return false;
            }
            for (int i = 0; i < entries.size(); i++) {
                if (entries.get(i).certificateId != expectedIds.get(i)) {
                    return false;
                }
            }
            try {
                JSONArray items = new JSONArray();
                for (Entry entry : entries) {
                    items.put(new JSONObject()
                            .put("certificateId", entry.certificateId)
                            .put("treeName", entry.treeName)
                            .put("claimed", entry.claimed));
                }
                cachedDates.put(date, new JSONObject()
                        .put("complete", true)
                        .put("items", items));
                root.put("version", VERSION);
                root.put("cid", cid);
                root.put("updatedAt", System.currentTimeMillis());
                if (!writeAtomically(file, root.toString())) return false;
                savedDateCount++;
                savedCertificateCount += entries.size();
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        private void indexCurrentCertificates(JSONArray certificates) {
            for (int i = 0; i < certificates.length(); i++) {
                JSONObject certificate = certificates.optJSONObject(i);
                if (certificate == null) continue;
                long id = certificate.optLong("certificateId", 0L);
                if (id <= 0L) continue;
                String date = dateOf(certificate.optLong("gmtCreate", 0L));
                List<Long> ids = currentIdsByDate.get(date);
                if (ids == null) {
                    ids = new ArrayList<>();
                    currentIdsByDate.put(date, ids);
                }
                ids.add(id);
            }
        }

        private void loadValidHistoricalDates() {
            for (Map.Entry<String, List<Long>> current
                    : currentIdsByDate.entrySet()) {
                String date = current.getKey();
                if (isToday(date)) continue;
                JSONObject cachedDate = cachedDates.optJSONObject(date);
                if (cachedDate == null || !cachedDate.optBoolean("complete")) continue;
                JSONArray items = cachedDate.optJSONArray("items");
                if (!sameIds(current.getValue(), items)) continue;
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i);
                    long id = item.optLong("certificateId", 0L);
                    cachedEntries.put(id, new Entry(
                            id,
                            date,
                            item.optString("treeName", "未知"),
                            item.optBoolean("claimed")));
                }
                cachedDateCount++;
            }
        }

        private static boolean sameIds(List<Long> expected, JSONArray items) {
            if (items == null || expected.size() != items.length()) return false;
            for (int i = 0; i < expected.size(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null
                        || item.optLong("certificateId", 0L) != expected.get(i)) {
                    return false;
                }
            }
            return true;
        }
    }

    private static JSONObject readRoot(File file, String cid) {
        if (file == null || !file.isFile()) return newRoot(cid);
        StringBuilder text = new StringBuilder((int) Math.min(file.length(), 1048576L));
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            char[] buffer = new char[8192];
            int count;
            while ((count = reader.read(buffer)) >= 0) {
                text.append(buffer, 0, count);
            }
            JSONObject root = new JSONObject(text.toString());
            if (root.optInt("version") == VERSION
                    && cid.equals(root.optString("cid"))) {
                return root;
            }
        } catch (Throwable ignored) {}
        return newRoot(cid);
    }

    private static JSONObject newRoot(String cid) {
        try {
            return new JSONObject()
                    .put("version", VERSION)
                    .put("cid", cid)
                    .put("dates", new JSONObject());
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    private static boolean writeAtomically(File file, String content) {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File temporary = new File(file.getPath() + ".tmp");
        try (FileOutputStream output = new FileOutputStream(temporary);
             OutputStreamWriter writer =
                     new OutputStreamWriter(output, StandardCharsets.UTF_8)) {
            writer.write(content);
            writer.flush();
            output.getFD().sync();
        } catch (Throwable ignored) {
            temporary.delete();
            return false;
        }
        if (!temporary.renameTo(file)) {
            if (file.exists()) file.delete();
            return temporary.renameTo(file);
        }
        return true;
    }

    private static boolean isToday(String date) {
        return DATE_FORMAT.format(new Date()).equals(date);
    }

    private static String dateOf(long timestamp) {
        return timestamp <= 0L
                ? "时间未知" : DATE_FORMAT.format(new Date(timestamp));
    }

    private static String safeName(String value) {
        return value == null
                ? "unknown" : value.replaceAll("[^A-Za-z0-9._-]", "_");
    }
}
