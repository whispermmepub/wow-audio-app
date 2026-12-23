package com.whisper.wowaudio;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Deterministically divides speech text into bounded pieces and labels the pause after each one.
 * Pause durations are milliseconds; this class never sleeps or otherwise blocks.
 */
public final class NaraSpeechChunker {
    public static final int MAX_CODE_POINTS = 200;
    public static final int MIN_PLAYBACK_CHUNK_CODE_POINTS = 100;

    public enum PauseClass {
        ORDINARY(95),
        PUNCTUATION(115),
        QUESTION_OR_EXCLAMATION(175),
        FULL_STOP(190),
        ELLIPSIS(205),
        PARAGRAPH(320),
        CHAPTER(320);

        public final int durationMs;

        PauseClass(int durationMs) {
            this.durationMs = durationMs;
        }
    }

    /** A non-empty, exact substring of the input and the pause to use after it. */
    public static final class Chunk {
        public final String text;
        public final PauseClass pauseClass;
        public final int pauseMs;

        private Chunk(String text, PauseClass pauseClass) {
            this.text = text;
            this.pauseClass = pauseClass;
            this.pauseMs = pauseClass.durationMs;
        }
    }

    private NaraSpeechChunker() {}

    /**
     * Splits text, recognizing blank-line paragraph boundaries. A final non-paragraph chunk is
     * labeled from its terminal punctuation, or as an ordinary boundary when it has none.
     * Null and empty input produce no chunks.
     */
    public static List<Chunk> split(String text) {
        return splitInternal(text, false, false);
    }

    /**
     * Splits one chapter and marks its final chunk as a chapter boundary (320 ms), even when the
     * final spoken character is punctuation. Paragraph boundaries within the text remain distinct.
     */
    public static List<Chunk> splitChapter(String text) {
        return splitInternal(text, true, false);
    }

    /** Playback variant: retain punctuation inside longer utterances to amortize model-call overhead. */
    public static List<Chunk> splitForPlayback(String text) {
        return splitInternal(text, false, true);
    }

    /** Playback variant with explicit chapter-end pause classification. */
    public static List<Chunk> splitChapterForPlayback(String text) {
        return splitInternal(text, true, true);
    }

    private static List<Chunk> splitInternal(String text, boolean chapterEnd, boolean coalesceShortSentences) {
        if (text == null || text.isEmpty()) return Collections.emptyList();

        List<Chunk> chunks = new ArrayList<>();
        int start = 0;
        int remainingCodePoints = text.codePointCount(0, text.length());
        while (start < text.length()) {
            int maxEnd = text.offsetByCodePoints(start,
                    Math.min(MAX_CODE_POINTS, remainingCodePoints));
            Boundary natural = coalesceShortSentences
                    ? findPlaybackBoundary(text, start, maxEnd)
                    : findNaturalBoundary(text, start, maxEnd);
            if (natural != null) {
                PauseClass pause = chapterEnd && natural.end == text.length()
                        ? PauseClass.CHAPTER : natural.pauseClass;
                addChunk(chunks, text, start, natural.end, pause);
                remainingCodePoints -= text.codePointCount(start, natural.end);
                start = natural.end;
                continue;
            }

            if (maxEnd == text.length()) {
                PauseClass pause = chapterEnd ? PauseClass.CHAPTER : endingClass(text, start, maxEnd);
                addChunk(chunks, text, start, maxEnd, pause);
                break;
            }

            int fallbackEnd = lastWhitespaceEnd(text, start, maxEnd);
            if (fallbackEnd <= start) fallbackEnd = maxEnd;
            addChunk(chunks, text, start, fallbackEnd, PauseClass.ORDINARY);
            remainingCodePoints -= text.codePointCount(start, fallbackEnd);
            start = fallbackEnd;
        }
        return Collections.unmodifiableList(chunks);
    }

    private static void addChunk(List<Chunk> chunks, String text, int start, int end,
            PauseClass pauseClass) {
        if (end > start) chunks.add(new Chunk(text.substring(start, end), pauseClass));
    }

    private static Boundary findNaturalBoundary(String text, int start, int maxEnd) {
        Boundary firstPunctuation = null;
        int index = start;
        while (index < maxEnd) {
            int cp = text.codePointAt(index);
            if (isLineBreak(cp)) {
                int paragraphEnd = paragraphBoundaryEnd(text, index, maxEnd);
                if (paragraphEnd > start) {
                    // Keep the blank-line separator attached to the preceding spoken text instead
                    // of creating a whitespace-only piece after sentence punctuation.
                    return new Boundary(paragraphEnd, PauseClass.PARAGRAPH);
                }
            }

            PauseClass punctuation = punctuationClass(cp);
            if (punctuation != null) {
                int end = punctuationSequenceEnd(text, index, maxEnd);
                if (cp == '.' && countDots(text, index, end) >= 3) {
                    punctuation = PauseClass.ELLIPSIS;
                }
                end = includeClosingQuotes(text, end);
                if (end <= maxEnd && firstPunctuation == null) {
                    firstPunctuation = new Boundary(end, punctuation);
                }
            }
            index += Character.charCount(cp);
        }
        return firstPunctuation;
    }

    /**
     * Keeps short sentence punctuation in the utterance sent to Nara so one ONNX call can speak
     * several sentences. Paragraph breaks remain hard boundaries; a terminal punctuation boundary
     * is chosen only once the current utterance has reached a useful minimum size.
     */
    private static Boundary findPlaybackBoundary(String text, int start, int maxEnd) {
        Boundary candidate = null;
        int index = start;
        while (index < maxEnd) {
            int cp = text.codePointAt(index);
            if (isLineBreak(cp)) {
                int paragraphEnd = paragraphBoundaryEnd(text, index, maxEnd);
                if (paragraphEnd > start) return new Boundary(paragraphEnd, PauseClass.PARAGRAPH);
            }

            PauseClass punctuation = punctuationClass(cp);
            if (punctuation != null) {
                int end = punctuationSequenceEnd(text, index, maxEnd);
                if (cp == '.' && countDots(text, index, end) >= 3)
                    punctuation = PauseClass.ELLIPSIS;
                end = includeClosingQuotes(text, end);
                if (end <= maxEnd && text.codePointCount(start, end) >= MIN_PLAYBACK_CHUNK_CODE_POINTS) {
                    int boundaryEnd = includeTrailingWhitespaceAtEnd(text, end, maxEnd);
                    candidate = new Boundary(boundaryEnd, punctuation);
                }
            }
            index += Character.charCount(cp);
        }
        return candidate;
    }

    private static int includeTrailingWhitespaceAtEnd(String text, int end, int limit) {
        if (limit != text.length()) return end;
        int index = end;
        while (index < limit) {
            int cp = text.codePointAt(index);
            if (!Character.isWhitespace(cp)) return end;
            index += Character.charCount(cp);
        }
        return index;
    }

    private static int paragraphBoundaryEnd(String text, int firstBreak, int limit) {
        int index = consumeLineBreak(text, firstBreak);
        while (index < limit && isHorizontalWhitespace(text.codePointAt(index))) {
            index += Character.charCount(text.codePointAt(index));
        }
        if (index >= limit || !isLineBreak(text.codePointAt(index))) return -1;

        index = consumeLineBreak(text, index);
        while (index < limit && isHorizontalWhitespace(text.codePointAt(index))) {
            index += Character.charCount(text.codePointAt(index));
        }
        return index;
    }

    private static int consumeLineBreak(String text, int index) {
        int cp = text.codePointAt(index);
        int end = index + Character.charCount(cp);
        if (cp == '\r' && end < text.length() && text.codePointAt(end) == '\n') end++;
        return end;
    }

    private static boolean isLineBreak(int cp) {
        return cp == '\n' || cp == '\r' || cp == 0x2028 || cp == 0x2029;
    }

    private static boolean isHorizontalWhitespace(int cp) {
        return Character.isWhitespace(cp) && !isLineBreak(cp);
    }

    private static int punctuationSequenceEnd(String text, int start, int limit) {
        int first = text.codePointAt(start);
        int end = start + Character.charCount(first);
        if (first == '.' || first == 0x2026 || first == '?' || first == '!') {
            while (end < limit) {
                int next = text.codePointAt(end);
                if ((first == '.' && next == '.')
                        || (first == 0x2026 && next == 0x2026)
                        || ((first == '?' || first == '!') && (next == '?' || next == '!'))) {
                    end += Character.charCount(next);
                } else {
                    break;
                }
            }
        }
        return end;
    }

    private static int countDots(String text, int start, int end) {
        int count = 0;
        for (int index = start; index < end; index++) {
            if (text.codePointAt(index) == '.') count++;
        }
        return count;
    }

    private static int includeClosingQuotes(String text, int end) {
        while (end < text.length() && isClosingQuote(text.codePointAt(end))) {
            end += Character.charCount(text.codePointAt(end));
        }
        return end;
    }

    private static boolean isClosingQuote(int cp) {
        return cp == '"' || cp == '\'' || cp == ')' || cp == ']' || cp == '}'
                || cp == 0x2019 || cp == 0x201D || cp == 0x00BB;
    }

    private static PauseClass punctuationClass(int cp) {
        if (cp == '?' || cp == '!' || cp == 0x00A1 || cp == 0x00BF) {
            return PauseClass.QUESTION_OR_EXCLAMATION;
        }
        if (cp == 0x2026) return PauseClass.ELLIPSIS;
        if (cp == '.' || cp == 0x0964 || cp == 0x104B) return PauseClass.FULL_STOP;
        if (cp == ',' || cp == ';' || cp == ':' || cp == 0x104A) {
            return PauseClass.PUNCTUATION;
        }
        return null;
    }

    private static int lastWhitespaceEnd(String text, int start, int maxEnd) {
        int index = start;
        int lastEnd = -1;
        while (index < maxEnd) {
            int cp = text.codePointAt(index);
            int end = index + Character.charCount(cp);
            if (Character.isWhitespace(cp)) lastEnd = end;
            index = end;
        }
        return lastEnd;
    }

    private static PauseClass endingClass(String text, int start, int end) {
        int index = end;
        while (index > start && Character.isWhitespace(text.codePointBefore(index))) {
            index -= Character.charCount(text.codePointBefore(index));
        }
        while (index > start && isClosingQuote(text.codePointBefore(index))) {
            index -= Character.charCount(text.codePointBefore(index));
        }
        if (index <= start) return PauseClass.ORDINARY;

        int last = text.codePointBefore(index);
        PauseClass result = punctuationClass(last);
        if (result == PauseClass.ELLIPSIS) return result;
        if (last == '.') {
            int dots = 0;
            while (index > start && text.codePointBefore(index) == '.') {
                index--;
                dots++;
            }
            return dots >= 3 ? PauseClass.ELLIPSIS : PauseClass.FULL_STOP;
        }
        return result == null ? PauseClass.ORDINARY : result;
    }

    private static final class Boundary {
        final int end;
        final PauseClass pauseClass;

        Boundary(int end, PauseClass pauseClass) {
            this.end = end;
            this.pauseClass = pauseClass;
        }
    }
}
