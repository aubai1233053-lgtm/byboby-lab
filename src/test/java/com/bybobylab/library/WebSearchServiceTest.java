package com.bybobylab.library;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.library.WebSearchService.Entry;
import com.bybobylab.library.WebSearchService.Site;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The history of songs looked up on the web, and the addresses of the search pages. */
class WebSearchServiceTest {

    @Test
    void addressesCarryTheTextSafelyEncoded() {
        assertEquals("https://www.google.com/search?q=Metallica+One", WebSearchService.url(Site.GOOGLE, "  Metallica   One "));
        assertEquals("https://www.youtube.com/results?search_query=AC%2FDC+%26+%22T.N.T.%22+100%25", WebSearchService.url(Site.YOUTUBE, "AC/DC & \"T.N.T.\" 100%"));
        assertEquals("https://www.google.com/search?q=Mot%C3%B6rhead+%23+a%3Db%3Fc", WebSearchService.url(Site.GOOGLE, "Motörhead # a=b?c"),
                "nothing typed may end the query or start another parameter");
    }

    @Test
    void textIsTrimmedCollapsedAndLimited() {
        assertEquals("", WebSearchService.normalize(null));
        assertEquals("", WebSearchService.normalize(" \t "));
        assertEquals("Fade to Black", WebSearchService.normalize("  Fade \t to\n Black "));
        assertEquals(WebSearchService.MAX_LENGTH, WebSearchService.normalize("x".repeat(500)).length());
    }

    @Test
    void aRepeatedSearchMovesToTheTopInsteadOfAppearingTwice(@TempDir Path dir) {
        try (MusicFixture f = new MusicFixture(dir)) {
            WebSearchService searches = new WebSearchService(f.db, f.settings);
            AtomicInteger changes = new AtomicInteger();
            searches.addChangeListener(changes::incrementAndGet);
            assertTrue(searches.history(10).isEmpty());

            Entry puppets = searches.record("Master of Puppets", 1_000);
            searches.record("Creep", 2_000);
            searches.record("Change", 3_000);
            assertEquals(List.of("Change", "Creep", "Master of Puppets"), queries(searches.history(10)));
            assertEquals(1, puppets.times());

            Entry again = searches.record("  master OF   puppets ", 4_000);
            assertEquals(puppets.id(), again.id(), "the same words in another spelling are the same search");
            assertEquals(2, again.times());
            assertEquals(1_000, again.firstSearchedAt());
            assertEquals(4_000, again.lastSearchedAt());
            assertEquals("Master of Puppets", again.query(), "the first spelling is kept");
            assertEquals(List.of("Master of Puppets", "Change", "Creep"), queries(searches.history(10)));
            assertEquals(List.of("Master of Puppets", "Change"), queries(searches.history(2)));
            assertEquals(4, changes.get());

            assertThrows(IllegalArgumentException.class, () -> searches.record("   ", 5_000));
            assertEquals(3, searches.history(10).size());
        }
    }

    @Test
    void entriesCanBeRemovedAndTheHistoryCleared(@TempDir Path dir) {
        try (MusicFixture f = new MusicFixture(dir)) {
            WebSearchService searches = new WebSearchService(f.db, f.settings);
            Entry one = searches.record("One", 1_000);
            searches.record("Duality", 2_000);
            searches.remove(one.id());
            assertEquals(List.of("Duality"), queries(searches.history(10)));
            searches.clear();
            assertTrue(searches.history(10).isEmpty());
            assertEquals(1, searches.record("One", 3_000).times(), "a removed search starts counting again");
        }
    }

    @Test
    void theHistoryIsFilteredByWords() {
        Entry entry = new Entry(1, "Metallica Master of Puppets", 0, 0, 1);
        assertTrue(WebSearchService.matches(entry, ""));
        assertTrue(WebSearchService.matches(entry, "puppets METAL"));
        assertFalse(WebSearchService.matches(entry, "puppets megadeth"));
    }

    @Test
    void siteAndAutomaticSearchAreSettings(@TempDir Path dir) {
        try (MusicFixture f = new MusicFixture(dir)) {
            WebSearchService searches = new WebSearchService(f.db, f.settings);
            assertEquals(Site.GOOGLE, searches.site());
            assertTrue(searches.automatic());
            searches.setSite(Site.YOUTUBE);
            searches.setAutomatic(false);
            WebSearchService reopened = new WebSearchService(f.db, f.settings);
            assertEquals(Site.YOUTUBE, reopened.site());
            assertFalse(reopened.automatic());
            f.settings.put(WebSearchService.SITE_KEY, "ALTAVISTA");
            assertEquals(Site.GOOGLE, reopened.site(), "an unknown stored name falls back to the default");
        }
    }

    private static List<String> queries(List<Entry> entries) { return entries.stream().map(Entry::query).toList(); }
}
