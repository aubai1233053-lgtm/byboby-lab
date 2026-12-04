package com.bybobylab.library;

import java.util.logging.Level;
import java.util.logging.Logger;
import org.jaudiotagger.audio.wav.WavOptions;
import org.jaudiotagger.tag.TagOptionSingleton;

/** One-time configuration of the jaudiotagger library, shared by {@link MetadataReader} and {@link MetadataWriter}. */
final class TaggerSetup {
    // jaudiotagger reports routine progress ("Writing tag to file:Done") at SEVERE; failures reach us as exceptions
    // instead. The reference is kept so that the configured level is not lost when the logger is collected.
    private static final Logger TAGGER_LOG = Logger.getLogger("org.jaudiotagger");

    static {
        TAGGER_LOG.setLevel(Level.OFF);
        // WAV files may carry tags in a LIST-INFO chunk, an ID3 chunk or both: prefer ID3, fall back to INFO
        TagOptionSingleton.getInstance().setWavOptions(WavOptions.READ_ID3_UNLESS_ONLY_INFO);
    }

    private TaggerSetup() {}

    /** Triggers the static configuration; cheap to call repeatedly. */
    static void ensure() {}
}
