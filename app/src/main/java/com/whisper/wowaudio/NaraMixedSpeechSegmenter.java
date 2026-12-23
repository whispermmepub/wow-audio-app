package com.whisper.wowaudio;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Preserves a passage while separating Latin words from Burmese text for local synthesis routing. */
final class NaraMixedSpeechSegmenter {
    enum Language { BURMESE, ENGLISH }

    static final class Segment {
        final Language language;
        final String text;

        Segment(Language language, String text) {
            this.language = language;
            this.text = text;
        }
    }

    private NaraMixedSpeechSegmenter() { }

    static List<Segment> split(String text) {
        if (text == null || text.isEmpty()) return Collections.emptyList();
        List<Segment> output = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        Language currentLanguage = null;
        for (int index = 0; index < text.length();) {
            int codePoint = text.codePointAt(index);
            int end = index + Character.charCount(codePoint);
            Language nextLanguage = languageAt(text, index, codePoint, currentLanguage);
            if (nextLanguage == null) {
                current.appendCodePoint(codePoint);
            } else {
                if (currentLanguage != null && currentLanguage != nextLanguage) {
                    add(output, currentLanguage, current);
                    current.setLength(0);
                }
                currentLanguage = nextLanguage;
                current.appendCodePoint(codePoint);
            }
            index = end;
        }
        if (currentLanguage != null) add(output, currentLanguage, current);
        else if (current.length() > 0) add(output, Language.BURMESE, current);
        return Collections.unmodifiableList(output);
    }

    private static Language languageAt(String text, int index, int codePoint, Language current) {
        if (isLatinLetter(codePoint)) return Language.ENGLISH;
        if (isAsciiDigit(codePoint) && (current == Language.ENGLISH || isInsideLatinToken(text, index)))
            return Language.ENGLISH;
        if (Character.isLetter(codePoint) || Character.isDigit(codePoint)) return Language.BURMESE;
        if (isApostrophe(codePoint) && current == Language.ENGLISH) return Language.ENGLISH;
        return null;
    }

    private static boolean isInsideLatinToken(String text, int index) {
        int left = index;
        while (left > 0) {
            int cp = text.codePointBefore(left);
            if (!isLatinTokenChar(cp)) break;
            left -= Character.charCount(cp);
        }
        int right = index;
        while (right < text.length()) {
            int cp = text.codePointAt(right);
            if (!isLatinTokenChar(cp)) break;
            right += Character.charCount(cp);
        }
        for (int offset = left; offset < right;) {
            int cp = text.codePointAt(offset);
            if (isLatinLetter(cp)) return true;
            offset += Character.charCount(cp);
        }
        return false;
    }

    private static boolean isLatinTokenChar(int codePoint) {
        return isLatinLetter(codePoint) || isAsciiDigit(codePoint)
                || isApostrophe(codePoint) || codePoint == '-';
    }

    private static boolean isAsciiDigit(int codePoint) {
        return codePoint >= '0' && codePoint <= '9';
    }

    private static boolean isLatinLetter(int codePoint) {
        return Character.isLetter(codePoint)
                && Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.LATIN;
    }

    private static boolean isApostrophe(int codePoint) {
        return codePoint == '\'' || codePoint == 0x2019;
    }

    private static void add(List<Segment> output, Language language, StringBuilder text) {
        if (text.length() == 0) return;
        output.add(new Segment(language, text.toString()));
    }
}
