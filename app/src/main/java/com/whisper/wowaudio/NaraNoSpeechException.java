package com.whisper.wowaudio;

import java.io.IOException;

/** A Burmese span contained no pronounceable phonemes and may be skipped without ending playback. */
final class NaraNoSpeechException extends IOException {
    NaraNoSpeechException() {
        super("This text produced no Burmese speech sounds");
    }
}
