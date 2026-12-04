package com.bybobylab.library;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** LRC parsing: time-stamp formats, repeated stamps, offsets, id tags, and finding the current line. */
class LrcParserTest {

    @Test
    void parsesTimeStampsInEveryCommonFormat() {
        Lyrics lyrics = LrcParser.parse("""
                [ar:Somebody]
                [ti:Song]
                [length:03:10]
                [00:12.50]hundredths
                [01:02.345]thousandths
                [00:05]no fraction
                [02:03:25]colon fraction
                [0:01.5]single digits

                free text without a stamp is skipped
                [00:20.00]<00:20.00>word <00:20.60>stamps <00:21.10>removed
                """, "song.lrc");
        assertTrue(lyrics.synced());
        assertEquals("song.lrc", lyrics.source());
        assertEquals(List.of("single digits", "no fraction", "hundredths", "word stamps removed", "thousandths", "colon fraction"),
                lyrics.lines().stream().map(Lyrics.Line::text).toList());
        assertEquals(1.5, lyrics.lines().get(0).seconds(), 1e-9);
        assertEquals(5.0, lyrics.lines().get(1).seconds(), 1e-9);
        assertEquals(12.5, lyrics.lines().get(2).seconds(), 1e-9);
        assertEquals(62.345, lyrics.lines().get(4).seconds(), 1e-9);
        assertEquals(123.25, lyrics.lines().get(5).seconds(), 1e-9);
    }

    @Test
    void repeatsLinesWithSeveralStampsAndKeepsEmptyLines() {
        Lyrics lyrics = LrcParser.parse("[00:10.00][00:30.00] [00:50.00]Chorus\n[00:20.00]Verse\n[00:25.00]\n", "x.lrc");
        assertEquals(List.of("Chorus", "Verse", "", "Chorus", "Chorus"), lyrics.lines().stream().map(Lyrics.Line::text).toList());
        assertEquals(List.of(10.0, 20.0, 25.0, 30.0, 50.0), lyrics.lines().stream().map(Lyrics.Line::seconds).toList());
    }

    @Test
    void appliesTheOffsetTagWhereverItStands() {
        Lyrics earlier = LrcParser.parse("[00:10.00]a\n[offset:+500]\n[00:20.00]b", "x.lrc");
        assertEquals(List.of(9.5, 19.5), earlier.lines().stream().map(Lyrics.Line::seconds).toList());
        Lyrics later = LrcParser.parse("[offset: -1500]\n[00:10.00]a", "x.lrc");
        assertEquals(11.5, later.lines().get(0).seconds(), 1e-9);
        Lyrics clamped = LrcParser.parse("[offset:5000]\n[00:01.00]a", "x.lrc");
        assertEquals(0.0, clamped.lines().get(0).seconds(), 1e-9);
    }

    @Test
    void findsTheLineForAPosition() {
        Lyrics lyrics = LrcParser.parse("[00:10.00]a\n[00:20.00]b\n[00:30.00]c", "x.lrc");
        assertEquals(-1, lyrics.lineAt(0));
        assertEquals(-1, lyrics.lineAt(9.99));
        assertEquals(0, lyrics.lineAt(10.0));
        assertEquals(0, lyrics.lineAt(19.9));
        assertEquals(1, lyrics.lineAt(20.0));
        assertEquals(2, lyrics.lineAt(500));
        assertEquals(-1, Lyrics.plain("a\nb", "t").lineAt(15), "plain lyrics have no current line");
    }

    @Test
    void textWithoutStampsBecomesPlainLyrics() {
        Lyrics lyrics = LrcParser.parse("[ar:Somebody]\nJust words\nmore words\n", "x.lrc");
        assertFalse(lyrics.synced());
        assertEquals(List.of("Just words", "more words"), lyrics.lines().stream().map(Lyrics.Line::text).toList());
        assertTrue(LrcParser.parse("   ", "x").isEmpty());
        assertTrue(LrcParser.parse(null, "x").isEmpty());
        assertTrue(Lyrics.plain("", "x").isEmpty());
        assertTrue(LrcParser.looksLikeLrc("intro\n[00:01.00]line"));
        assertFalse(LrcParser.looksLikeLrc("no [brackets] with times"));
        assertEquals("first", LrcParser.parse((char) 0xFEFF + "[00:01.00]first", "bom.lrc").lines().get(0).text());
    }
}
