package com.bybobylab.library;

import com.bybobylab.database.Database;
import com.bybobylab.settings.SettingsService;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Songs looked up on the web from the MUSIC search field: builds the address of the search page and keeps
 * the history of what was searched, so that a search can be opened again.
 *
 * <p>Byboby-lab does not download or play anything from the web. A search is a page of the chosen site, shown
 * by the user's own browser; this service only knows its address and remembers the words. A text that is
 * searched again (in any spelling of upper and lower case) moves to the top of the history instead of
 * appearing twice.
 */
public final class WebSearchService {
    /** Setting: the name of the {@link Site} searches are opened on. */
    public static final String SITE_KEY = "music.webSearch.site";
    /** Setting: search the web by itself when a search finds nothing in the library. */
    public static final String AUTO_KEY = "music.webSearch.auto";
    /** Longest text that is searched and stored; anything beyond is cut off. */
    public static final int MAX_LENGTH = 200;

    /** Where a search is opened. */
    public enum Site {
        GOOGLE("Google", "https://www.google.com/search?q="),
        YOUTUBE("YouTube", "https://www.youtube.com/results?search_query=");

        private final String label, prefix;

        Site(String label, String prefix) {
            this.label = label;
            this.prefix = prefix;
        }

        public String label() { return label; }
    }

    /** One remembered search. {@code times} counts how often it was searched. */
    public record Entry(long id, String query, long firstSearchedAt, long lastSearchedAt, int times) {}

    private final Database db;
    private final SettingsService settings;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    public WebSearchService(Database db, SettingsService settings) {
        this.db = db;
        this.settings = settings;
    }

    /** The text as it is searched and stored: trimmed, inner white space collapsed, at most {@value #MAX_LENGTH} characters. */
    public static String normalize(String query) {
        String text = query == null ? "" : query.strip().replaceAll("\\s+", " ");
        return text.length() <= MAX_LENGTH ? text : text.substring(0, MAX_LENGTH).strip();
    }

    /** The address of the page that shows the results for {@code query} on {@code site}. */
    public static String url(Site site, String query) { return site.prefix + URLEncoder.encode(normalize(query), StandardCharsets.UTF_8); }

    public Site site() {
        try {
            return Site.valueOf(settings.getString(SITE_KEY, Site.GOOGLE.name()));
        } catch (IllegalArgumentException unknown) {
            return Site.GOOGLE;
        }
    }

    public void setSite(Site site) { settings.put(SITE_KEY, site.name()); }

    /** Whether a search that finds nothing in the library is passed on to the web without being asked. */
    public boolean automatic() { return settings.getBoolean(AUTO_KEY, true); }

    public void setAutomatic(boolean on) { settings.put(AUTO_KEY, on); }

    /**
     * Remembers that {@code query} was searched at {@code nowMillis}. Blocking database access.
     *
     * @return the history entry - a new one, or the existing one with its time and count updated
     * @throws IllegalArgumentException when the text is empty
     */
    public Entry record(String query, long nowMillis) {
        String text = normalize(query);
        if (text.isEmpty()) throw new IllegalArgumentException("There is nothing to search for.");
        Entry entry = db.writeReturning(c -> {
            try (PreparedStatement update = c.prepareStatement("UPDATE web_searches SET last_at = ?, times = times + 1 WHERE query = ?")) {
                update.setLong(1, nowMillis);
                update.setString(2, text);
                if (update.executeUpdate() == 0) {
                    try (PreparedStatement insert = c.prepareStatement("INSERT INTO web_searches (query, first_at, last_at, times) VALUES (?, ?, ?, 1)")) {
                        insert.setString(1, text);
                        insert.setLong(2, nowMillis);
                        insert.setLong(3, nowMillis);
                        insert.executeUpdate();
                    }
                }
            }
            try (PreparedStatement select = c.prepareStatement("SELECT id, query, first_at, last_at, times FROM web_searches WHERE query = ?")) {
                select.setString(1, text);
                try (ResultSet rs = select.executeQuery()) {
                    rs.next();
                    return read(rs);
                }
            }
        });
        changed();
        return entry;
    }

    /** The remembered searches, the most recent first. Blocking database query. */
    public List<Entry> history(int limit) {
        return db.read(c -> {
            List<Entry> list = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT id, query, first_at, last_at, times FROM web_searches ORDER BY last_at DESC, id DESC LIMIT ?")) {
                ps.setInt(1, Math.max(0, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(read(rs));
                }
            }
            return list;
        });
    }

    /** Whether {@code entry} contains every word of {@code filter} (upper and lower case alike); a blank filter matches everything. */
    public static boolean matches(Entry entry, String filter) {
        String text = entry.query().toLowerCase(Locale.ROOT);
        for (String word : normalize(filter).toLowerCase(Locale.ROOT).split(" ")) {
            if (!word.isEmpty() && !text.contains(word)) return false;
        }
        return true;
    }

    /** Forgets one search. */
    public void remove(long id) {
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM web_searches WHERE id = ?")) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
        });
        changed();
    }

    /** Forgets every search. */
    public void clear() {
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM web_searches")) {
                ps.executeUpdate();
            }
        });
        changed();
    }

    /** Calls {@code listener} after the history has changed, on the thread that changed it. */
    public void addChangeListener(Runnable listener) { listeners.add(listener); }

    private void changed() { listeners.forEach(Runnable::run); }

    private static Entry read(ResultSet rs) throws java.sql.SQLException {
        return new Entry(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getInt(5));
    }
}
