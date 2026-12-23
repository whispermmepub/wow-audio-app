package com.whisper.wowaudio;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Nara Mini v1 Myanmar/Burmese-only text frontend, ported to Java.
 *
 * Copyright 2026 Nara contributors. Adapted from Nara Mini v1 frontend sources
 * at https://huggingface.co/YeeNyunn/nara-mini-v1, licensed under Apache-2.0.
 * This Java port is modified from the upstream Python implementation. Preserve
 * the accompanying nara_frontend/LICENSE and nara_frontend/NOTICE assets.
 *
 * This class has no Android dependency. Pass an asset opener so the caller can
 * supply app assets or test resources. English phonemization is not implemented.
 */
public final class NaraMyanmarFrontend {
    public static final String LEXICON_ASSET = "nara_frontend/lexicon_exceptions.tsv";
    public static final String MINED_RULES_ASSET = "nara_frontend/mined_rules.tsv";
    private static final String LONG_O = "\uE001";
    private static final String[] DIGITS = {"သုည", "တစ်", "နှစ်", "သုံး", "လေး", "ငါး", "ခြောက်", "ခုနစ်", "ရှစ်", "ကိုး"};
    private static final String[] PLACE = {"", "ဆယ်", "ရာ", "ထောင်", "သောင်း"};
    private static final String[] CREAKY = {"", "ဆယ့်", "ရာ့", "ထောင့်", ""};
    private static final Set<String> CLASSIFIERS = setOf(
            "ယောက်", "ခု", "ခါ", "နေ့", "ချက်", "ချောင်း", "လုံး", "ဖက်", "ကောင်", "ရက်", "မျိုး", "ပတ်",
            "ခေါက်", "စု", "ပါး", "စီး", "ဆူ", "ရွက်", "စောင်", "လက်", "ပင်", "အုပ်", "ထည်", "ခွန်း",
            "လှမ်း", "ဝိုင်း", "သျှူး", "ချောင်", "နာရီ", "မိနစ်", "လ", "နှစ်", "ကြိမ်", "ဦး", "ပုဒ်", "ခန်း", "တန်း");
    private static final Map<String, String> ONSET = onsetMap();
    private static final Map<String, String> ASPIRATE = mapOf(
            "m", "m̥", "n", "n̥", "ɲ", "ɲ̥", "ŋ", "ŋ̊", "l", "l̥", "j", "ʃ", "w", "w̥");
    private static final Map<String, String[]> VOWELS = vowelMap();
    private static final Map<String, String> RHYME_CLOSED = closedRhymeMap();
    private static final Map<String, String[]> RHYME_SPLIT = rhymeSplitMap();
    private static final Map<String, String> SYMBOL = symbolMap();
    private static final Map<String, String> VOICE = mapOf(
            "k", "g", "kʰ", "g", "s", "z", "sʰ", "z", "t", "d", "tʰ", "d", "p", "b", "pʰ", "b",
            "tɕ", "dʑ", "tɕʰ", "dʑ", "θ", "ð");
    private static final Map<String, String> INDEPENDENT = mapOf(
            "ဣ", "ʔ-i-ˀ", "ဤ", "ʔ-i-˧", "ဥ", "ʔ-u-ˀ", "ဦ", "ʔ-u-˧", "ဧ", "ʔ-e-˧", "ဩ", "ʔ-ɔ-˥", "ဪ", "ʔ-ɔ-˧");
    private static final Map<String, String> INDEPENDENT_NORMALIZE = mapOf(
            "ဣ", "အိ", "ဤ", "အီ", "ဥ", "အု", "ဦ", "အူ", "ဧ", "အေ", "ဩ", "အော", "ဪ", "အော်");
    private static final Set<String> AMBIGUOUS_NAMES = setOf("win", "may", "san", "u", "so", "soe", "ye", "tin", "ma");
    private static final Map<String, String> NAME_MAP = nameMap();

    /** Opens a relative app asset name, usually through AssetManager.open. */
    public interface AssetLoader {
        InputStream open(String assetName) throws IOException;
    }

    private static final class LexiconNode {
        final Map<Character, LexiconNode> children = new HashMap<>();
        String pronunciation;
    }

    private final LexiconNode lexiconRoot;
    private final Set<String> minedVoicing;
    private final Set<String> minedSchwa;

    public NaraMyanmarFrontend(AssetLoader assets) throws IOException {
        if (assets == null) throw new IllegalArgumentException("assets must not be null");
        Map<String, String> lex = new HashMap<>();
        try (BufferedReader reader = utf8(assets.open(LEXICON_ASSET))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                String[] fields = line.split("\\t", 3);
                if (fields.length >= 2) {
                    String key = normalizeMyanmar(fields[0]).replace("ော်", LONG_O).replace("ေါ်", LONG_O);
                    lex.put(key, fields[1]);
                }
            }
        }
        Set<String> voicing = new HashSet<>();
        Set<String> schwa = new HashSet<>();
        try (BufferedReader reader = utf8(assets.open(MINED_RULES_ASSET))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                String[] fields = line.split("\\t", 4);
                if (fields.length < 3) continue;
                ("voicing".equals(fields[0]) ? voicing : schwa).add(pair(fields[1], fields[2]));
            }
        }
        LexiconNode root = new LexiconNode();
        for (Map.Entry<String, String> entry : lex.entrySet()) {
            LexiconNode node = root;
            String key = entry.getKey();
            for (int i = 0; i < key.length(); i++)
                node = node.children.computeIfAbsent(key.charAt(i), ignored -> new LexiconNode());
            node.pronunciation = entry.getValue();
        }
        this.lexiconRoot = root;
        this.minedVoicing = Collections.unmodifiableSet(voicing);
        this.minedSchwa = Collections.unmodifiableSet(schwa);
    }

    /** Performs Nara's orthographic normalization (without number or name conversion). */
    public static String normalizeMyanmar(String value) {
        if (value == null || value.isEmpty()) return "";
        String text = value.replace("\u200B", "").replace("\uFEFF", "").replace("့်", "့်");
        text = text.replace("သြော်", "ဪ").replace("သြ", "ဩ");
        for (Map.Entry<String, String> entry : INDEPENDENT_NORMALIZE.entrySet()) {
            text = text.replace(entry.getKey(), entry.getValue());
        }
        text = text.replace("င်္", "င်");
        StringBuilder stacked = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isConsonant(c) && i + 1 < text.length() && text.charAt(i + 1) == '\u1039') {
                stacked.append(c).append('\u103A');
                i++;
            } else {
                stacked.append(c);
            }
        }
        text = stacked.toString().replace("ဿ", "သ်သ").replace("၎င်း", "လည်းကောင်း");
        return text.replace("၌", "နှိုက်").replace("၍", "ရွေ့").replace("၏", "အိ");
    }

    /** Converts supported ASCII and Myanmar numerals, percentages, currencies and decimals. */
    public String verbalizeNumbers(String value) {
        if (value == null || value.isEmpty()) return "";
        String text = normalizeWaDigits(value);
        StringBuilder out = new StringBuilder(text.length() + 24);
        for (int i = 0; i < text.length();) {
            if (!isDigit(text.charAt(i))) {
                out.append(text.charAt(i++));
                continue;
            }
            int start = i;
            int end = numberEnd(text, i);
            if (end == i) {
                out.append(text.charAt(i++));
                continue;
            }
            String raw = asciiDigits(text.substring(start, end).replace(",", ""));
            int after = end;
            int fracStart = -1;
            if (after < text.length() && text.charAt(after) == '.' && after + 1 < text.length() && isDigit(text.charAt(after + 1))) {
                fracStart = after + 1;
                after = fracStart;
                while (after < text.length() && isDigit(text.charAt(after))) after++;
            }
            boolean thousands = after < text.length() && (text.charAt(after) == 'k' || text.charAt(after) == 'K')
                    && (after + 1 >= text.length() || !isAsciiLetter(text.charAt(after + 1)));
            if (thousands) after++;
            int pctEnd = after;
            if (pctEnd < text.length() && Character.isWhitespace(text.charAt(pctEnd))) pctEnd++;
            boolean percent = pctEnd < text.length() && text.charAt(pctEnd) == '%';
            if (percent) after = pctEnd + 1;
            int curStart = after;
            if (curStart < text.length() && Character.isWhitespace(text.charAt(curStart))) curStart++;
            int currencyEnd = currencyEnd(text, curStart);
            boolean currency = currencyEnd > curStart;
            if (currency) after = currencyEnd;

            String spoken;
            if ((raw.length() > 1 && raw.charAt(0) == '0' && fracStart < 0) || raw.length() > 10) {
                spoken = digitByDigit(raw);
            } else {
                try {
                    long number = Long.parseLong(raw);
                    if (thousands) number *= 1000L;
                    spoken = numberWords(number);
                    if (fracStart >= 0) spoken += " ဒသမ " + digitByDigit(asciiDigits(text.substring(fracStart, afterFractionEnd(text, fracStart))));
                } catch (NumberFormatException overflow) {
                    spoken = digitByDigit(raw);
                }
            }
            if (percent) spoken += " ရာခိုင်နှုန်း";
            if (currency) spoken += " ကျပ်";
            out.append(' ').append(spoken).append(' ');
            i = after;
        }
        return cleanNumberSpaces(out.toString());
    }

    /** Replaces Nara's recognized title/name tokens; ambiguous short names require a name neighbor. */
    public String prepareNames(String value) {
        if (value == null || value.isEmpty()) return "";
        List<NameToken> words = nameTokens(value);
        if (words.isEmpty()) return value;
        StringBuilder out = new StringBuilder(value.length() + 20);
        int last = 0;
        for (int i = 0; i < words.size(); i++) {
            NameToken word = words.get(i);
            String lower = word.text.toLowerCase(java.util.Locale.ROOT);
            String pronunciation = NAME_MAP.get(lower);
            if (pronunciation == null) continue;
            if (AMBIGUOUS_NAMES.contains(lower)) {
                boolean prev = i > 0 && NAME_MAP.containsKey(words.get(i - 1).text.toLowerCase(java.util.Locale.ROOT))
                        && isWhitespaceOnly(value, words.get(i - 1).end, word.start);
                boolean next = i + 1 < words.size() && NAME_MAP.containsKey(words.get(i + 1).text.toLowerCase(java.util.Locale.ROOT))
                        && isWhitespaceOnly(value, word.end, words.get(i + 1).start);
                if (!prev && !next) continue;
            }
            out.append(value, last, word.start).append(pronunciation);
            last = word.end;
        }
        out.append(value, last, value.length());
        return out.toString();
    }

    /** Returns true when ASCII words remain outside the frontend's explicitly supported name map. */
    public boolean hasUnsupportedLatinWords(String value) {
        if (value == null || value.isEmpty()) return false;
        List<NameToken> candidates = nameTokens(value);
        for (int i = 0; i < value.length();) {
            if (!isAsciiLetter(value.charAt(i))) { i++; continue; }
            int start = i;
            while (i < value.length() && isAsciiLetter(value.charAt(i))) i++;
            int end = i;
            int candidateIndex = -1;
            for (int j = 0; j < candidates.size(); j++) {
                if (candidates.get(j).start == start && candidates.get(j).end == end) {
                    candidateIndex = j;
                    break;
                }
            }
            if (candidateIndex < 0) return true;
            NameToken word = candidates.get(candidateIndex);
            String lower = word.text.toLowerCase(java.util.Locale.ROOT);
            if (!NAME_MAP.containsKey(lower)) return true;
            if (AMBIGUOUS_NAMES.contains(lower)) {
                boolean prev = candidateIndex > 0
                        && NAME_MAP.containsKey(candidates.get(candidateIndex - 1).text.toLowerCase(java.util.Locale.ROOT))
                        && isWhitespaceOnly(value, candidates.get(candidateIndex - 1).end, word.start);
                boolean next = candidateIndex + 1 < candidates.size()
                        && NAME_MAP.containsKey(candidates.get(candidateIndex + 1).text.toLowerCase(java.util.Locale.ROOT))
                        && isWhitespaceOnly(value, word.end, candidates.get(candidateIndex + 1).start);
                if (!prev && !next) return true;
            }
        }
        return false;
    }

    /**
     * Phonemizes Burmese text and returns symbols used by Nara Mini v1's voice vocabulary.
     * This method does not verbalize numbers or replace Latin names; use phonemizePrepared
     * when that preprocessing is desired. Unsupported/unknown Burmese syllables are omitted,
     * matching the upstream frontend's key-error handling. English text is passed through.
     */
    public String phonemize(String value) {
        if (value == null || value.isEmpty()) return "";
        String normalized = normalizeMyanmar(value).replace("ော်", LONG_O).replace("ေါ်", LONG_O);
        List<Token> chunks = new ArrayList<>();
        for (int i = 0; i < normalized.length();) {
            LexiconNode node = lexiconRoot;
            String pronunciation = null;
            int hitEnd = -1;
            for (int scan = i; scan < normalized.length(); scan++) {
                node = node.children.get(normalized.charAt(scan));
                if (node == null) break;
                int end = scan + 1;
                if (node.pronunciation != null
                        && (end >= normalized.length() || !isMedialOrVowel(normalized.charAt(end)))) {
                    pronunciation = node.pronunciation;
                    hitEnd = end;
                }
            }
            if (pronunciation != null) {
                chunks.add(new Token(true, pronunciation));
                i = hitEnd;
            } else {
                chunks.add(new Token(false, normalized.substring(i, i + Character.charCount(normalized.codePointAt(i)))));
                i += Character.charCount(normalized.codePointAt(i));
            }
        }
        List<String> raw = new ArrayList<>();
        StringBuilder buffer = new StringBuilder();
        for (Token chunk : chunks) {
            if (!chunk.phonetic) {
                buffer.append(chunk.value);
            } else {
                if (buffer.length() > 0) {
                    flush(buffer.toString(), raw);
                    buffer.setLength(0);
                }
                addWords(chunk.value, raw);
            }
        }
        if (buffer.length() > 0) flush(buffer.toString(), raw);
        List<String> merged = mergeTokens(raw);
        StringBuilder result = new StringBuilder();
        for (String token : merged) {
            String mapped = mapToken(token);
            if (mapped.isEmpty()) continue;
            if (result.length() > 0) result.append(' ');
            result.append(mapped);
        }
        return result.toString();
    }

    /** Runs numeric verbalization, name preparation, then the Burmese G2P frontend. */
    public String phonemizePrepared(String value) {
        return phonemize(prepareNames(verbalizeNumbers(value)));
    }

    /** Returns the number/name-prepared input prior to G2P. */
    public String prepareText(String value) {
        return prepareNames(verbalizeNumbers(value));
    }

    private void flush(String text, List<String> out) {
        List<String> syllables = splitSyllables(text);
        List<String> run = new ArrayList<>();
        for (String syllable : syllables) {
            if (isSyllableStart(syllable) || syllable.indexOf(LONG_O) >= 0) {
                run.add(syllable);
            } else {
                closeRun(run, out);
                if ("၊".equals(syllable)) out.add(",");
                else if ("။".equals(syllable) || ".".equals(syllable)) out.add(".");
                else if (",".equals(syllable) || "?".equals(syllable) || "!".equals(syllable)) out.add(syllable);
                else if (!syllable.trim().isEmpty()) out.add(syllable);
                else out.add(" ");
            }
        }
        closeRun(run, out);
    }

    private void closeRun(List<String> run, List<String> out) {
        if (run.isEmpty()) return;
        List<String> parsed = new ArrayList<>(run.size());
        for (String syllable : run) {
            String parse = null;
            if (LONG_O.equals(syllable)) {
                parse = "ʔ-ɔ-˧";
            } else {
                try {
                    boolean special = syllable.indexOf(LONG_O) >= 0;
                    parse = parseSyllable(special ? syllable.replace(LONG_O, "ော") : syllable);
                    if (special && parse.endsWith("ɔ-˥")) parse = parse.substring(0, parse.length() - 3) + "ɔ-˧";
                } catch (IllegalArgumentException ignored) {
                    // As in upstream, an unparseable syllable is omitted; adjacent mined rules
                    // only act on successfully parsed syllables.
                }
            }
            parsed.add(parse);
        }
        for (int i = 0; i < run.size(); i++) {
            String syllable = run.get(i), parse = parsed.get(i);
            if (parse == null) continue;
            if ("တစ်".equals(syllable) && i + 1 < run.size() && titReduces(run, i)) {
                out.add("t-ə");
                continue;
            }
            String[] parts = parse.split("-");
            if (i > 0 && minedVoicing.contains(pair(run.get(i - 1), syllable))) {
                String voiced = VOICE.get(parts[0]);
                if (voiced != null) {
                    parts[0] = voiced;
                    parse = join(parts, "-");
                }
            }
            if (i + 1 < run.size() && minedSchwa.contains(pair(run.get(i + 1), syllable))) {
                parse = parts[0] + "-ə";
            }
            out.add(parse);
        }
        run.clear();
    }

    private static boolean titReduces(List<String> chunk, int index) {
        String next = chunk.get(index + 1);
        if (CLASSIFIERS.contains(next)) return true;
        if (index > 0) {
            String prev = chunk.get(index - 1), current = chunk.get(index);
            if (index + 2 < chunk.size() && prev.equals(chunk.get(index + 1)) && current.equals(chunk.get(index + 2))) return false;
            if (index >= 3 && prev.equals(chunk.get(index - 3)) && current.equals(chunk.get(index - 2))) return false;
            if (prev.equals(next)) return false;
        }
        return true;
    }

    private static List<String> splitSyllables(String text) {
        List<String> out = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length();) {
            char ch = text.charAt(i);
            if (isSyllableStart(ch)) {
                boolean finalConsonant = i + 1 < text.length() && text.charAt(i + 1) == '\u103A';
                if (current.length() > 0 && !finalConsonant) {
                    out.add(current.toString());
                    current.setLength(0);
                }
                current.append(ch);
                i++;
            } else if (isSyllableMark(ch) || ch == LONG_O.charAt(0)) {
                current.append(ch);
                i++;
            } else {
                if (current.length() > 0) {
                    out.add(current.toString());
                    current.setLength(0);
                }
                if (isLatinStart(text, i)) {
                    int end = i + 1;
                    while (end < text.length() && (isAsciiLetter(text.charAt(end)) || text.charAt(end) == '\'')) end++;
                    out.add(text.substring(i, end));
                    i = end;
                } else {
                    int cp = text.codePointAt(i);
                    out.add(text.substring(i, i + Character.charCount(cp)));
                    i += Character.charCount(cp);
                }
            }
        }
        if (current.length() > 0) out.add(current.toString());
        return out;
    }

    private static String parseSyllable(String syllable) {
        String independent = INDEPENDENT.get(syllable);
        if (independent != null) return independent;
        if (syllable.isEmpty() || !isConsonant(syllable.charAt(0))) throw new IllegalArgumentException();
        String base = syllable.substring(0, 1);
        int i = 1;
        StringBuilder medials = new StringBuilder();
        while (i < syllable.length() && isMedial(syllable.charAt(i))) medials.append(syllable.charAt(i++));
        StringBuilder vowels = new StringBuilder();
        while (i < syllable.length() && isVowel(syllable.charAt(i))) vowels.append(syllable.charAt(i++));
        String fin = "";
        if (i + 1 < syllable.length() && isConsonant(syllable.charAt(i)) && syllable.charAt(i + 1) == '\u103A') {
            fin = syllable.substring(i, i + 1);
            i += 2;
        }
        boolean anusvara = i < syllable.length() && syllable.charAt(i) == '\u1036';
        if (anusvara) i++;
        boolean dot1 = i < syllable.length() && syllable.charAt(i) == '\u1037';
        if (dot1) i++;
        boolean visarga = i < syllable.length() && syllable.charAt(i) == '\u1038';
        if (visarga) i++;
        boolean dot2 = i < syllable.length() && syllable.charAt(i) == '\u1037';
        if (dot2) i++;
        if (i != syllable.length()) throw new IllegalArgumentException();
        boolean dot = dot1 || dot2;
        String onset = ONSET.get(base);
        if (onset == null) throw new IllegalArgumentException();
        String medial = "";
        if (medials.indexOf("ှ") >= 0) {
            if (ASPIRATE.containsKey(onset)) onset = ASPIRATE.get(onset);
        }
        if (medials.indexOf("ျ") >= 0 || medials.indexOf("ြ") >= 0) {
            if ("k".equals(onset)) onset = "tɕ";
            else if ("kʰ".equals(onset)) onset = "tɕʰ";
            else if ("g".equals(onset)) onset = "dʑ";
            else if ("ŋ".equals(onset)) onset = "ɲ";
            else if (!"ʃ".equals(onset) && !"j".equals(onset)) medial = "j";
        }
        boolean hasW = medials.indexOf("ွ") >= 0;
        String vowelKey = vowels.toString().replace('ါ', 'ာ');
        // Python sorts by the explicit order "ေိီုူာဲ"; stable sorting is sufficient here.
        vowelKey = sortVowels(vowelKey);
        String rhyme;
        String tone;
        if (!fin.isEmpty() || anusvara) {
            String finalClass = anusvara ? "F_N" : finalClass(fin);
            if ("ယ".equals(fin)) {
                rhyme = "ို".equals(vowelKey) ? "o" : "ɛ"; tone = "˧";
            } else if ("လ".equals(fin) || "ဟ".equals(fin)) {
                String[] open = VOWELS.get(vowelKey);
                if (open == null) throw new IllegalArgumentException();
                rhyme = open[0]; tone = "˧";
            } else if ("ည".equals(fin)) {
                rhyme = "ေ".equals(vowelKey) ? "ɛ" : "e"; tone = "˧";
            } else if (finalClass != null) {
                String key = hasW && hasClosedW(finalClass) && vowelKey.isEmpty() ? "ွ" : vowelKey;
                if ("ွ".equals(key)) hasW = false;
                rhyme = RHYME_CLOSED.get(pair(key, finalClass));
                if (rhyme == null) throw new IllegalArgumentException();
                if ("ဝ".equals(base) && vowelKey.isEmpty()) {
                    if ("aʔ".equals(rhyme)) rhyme = "ʊʔ";
                    else if ("aɴ".equals(rhyme)) rhyme = "ʊɴ";
                }
                tone = rhyme.endsWith("ʔ") ? null : "˧";
            } else {
                throw new IllegalArgumentException();
            }
        } else {
            String[] open = VOWELS.get(vowelKey);
            if (open == null) throw new IllegalArgumentException();
            rhyme = open[0]; tone = open[1];
        }
        if (tone != null) {
            if (visarga) tone = "˥";
            else if (dot) tone = "ˀ";
        }
        if (hasW) medial += "w";
        StringBuilder result = new StringBuilder(onset);
        if (!medial.isEmpty()) result.append('-').append(medial);
        result.append('-').append(rhyme);
        if (tone != null) result.append('-').append(tone);
        return result.toString();
    }

    private static boolean hasClosedW(String cls) { return RHYME_CLOSED.containsKey(pair("ွ", cls)); }

    private static String finalClass(String fin) {
        if ("ကဂ".contains(fin)) return "F_K";
        if ("စဇ".contains(fin)) return "F_S";
        if ("တဒပဗဋဍသ".contains(fin)) return "F_T";
        if ("နမဏ".contains(fin)) return "F_N";
        if ("င".equals(fin)) return "F_NG";
        if ("ဉ".equals(fin)) return "F_NY";
        return null;
    }

    private static String sortVowels(String value) {
        final String order = "ေိီုူာဲ";
        List<Character> chars = new ArrayList<>();
        for (int i = 0; i < value.length(); i++) chars.add(value.charAt(i));
        Collections.sort(chars, Comparator.comparingInt(c -> order.indexOf(c) < 0 ? 99 : order.indexOf(c)));
        StringBuilder result = new StringBuilder(value.length());
        for (char c : chars) result.append(c);
        return result.toString();
    }

    private static List<String> mergeTokens(List<String> tokens) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens.get(i);
            if (" ".equals(token)) {
                String next = null;
                for (int j = i + 1; j < tokens.size(); j++) if (!" ".equals(tokens.get(j))) { next = tokens.get(j); break; }
                if (!out.isEmpty() && !isPunctuation(out.get(out.size() - 1)) && !isEnglishToken(out.get(out.size() - 1))
                        && (next == null || !isEnglishToken(next))) out.add(",");
            } else if (isPunctuation(token)) {
                if (!out.isEmpty() && ",".equals(out.get(out.size() - 1))) out.set(out.size() - 1, token);
                else if (!out.isEmpty() && isSentencePunctuation(out.get(out.size() - 1))) {
                    if (!token.equals(out.get(out.size() - 1))) out.add(token);
                } else out.add(token);
            } else out.add(token);
        }
        while (!out.isEmpty() && ",".equals(out.get(out.size() - 1))) out.remove(out.size() - 1);
        while (!out.isEmpty() && isPunctuation(out.get(0))) out.remove(0);
        return out;
    }

    private static String mapToken(String token) {
        if (isPunctuation(token) || isEnglishToken(token)) return token;
        if (token.indexOf('-') >= 0) {
            String[] parts = token.split("-", -1);
            if (parts.length < 2) return "";
            String tone = "˧".equals(parts[parts.length - 1]) || "˥".equals(parts[parts.length - 1]) || "ˀ".equals(parts[parts.length - 1])
                    ? parts[parts.length - 1] : null;
            int coreEnd = tone == null ? parts.length : parts.length - 1;
            if (coreEnd < 2) return "";
            StringBuilder out = new StringBuilder();
            String onset = SYMBOL.get(parts[0]);
            if (onset == null) return "";
            out.append(onset);
            for (int i = 1; i < coreEnd - 1; i++) {
                String medial = SYMBOL.get(parts[i]);
                if (medial == null) return "";
                out.append(medial);
            }
            String[] split = RHYME_SPLIT.get(parts[coreEnd - 1]);
            if (split == null) return "";
            for (String item : split) {
                String symbol = SYMBOL.get(item);
                out.append(symbol == null ? item : symbol);
            }
            if (tone != null) out.append(SYMBOL.get(tone));
            return out.toString();
        }
        // Upstream preserves Latin/IPA tokens but drops unparseable non-Latin input.
        return isEnglishToken(token) ? token : "";
    }

    private static void addWords(String value, List<String> out) {
        int i = 0;
        while (i < value.length()) {
            while (i < value.length() && Character.isWhitespace(value.charAt(i))) i++;
            int start = i;
            while (i < value.length() && !Character.isWhitespace(value.charAt(i))) i++;
            if (start < i) out.add(value.substring(start, i));
        }
    }

    private static boolean isEnglishToken(String token) {
        if (token.indexOf('-') >= 0) return false;
        for (int i = 0; i < token.length();) {
            int cp = token.codePointAt(i);
            if ((cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z') || cp == 0x00E6 || cp == 0x00F0
                    || cp == 0x03B8 || cp == 0x014B || cp == 0x0292 || (cp >= 0x0250 && cp <= 0x02AF)
                    || cp == 0x1D7B || cp == 0x02C8 || cp == 0x02CC || cp == 0x02D0) return true;
            i += Character.charCount(cp);
        }
        return false;
    }

    private static boolean isPunctuation(String token) {
        return ",".equals(token) || ".".equals(token) || "?".equals(token) || "!".equals(token);
    }
    private static boolean isSentencePunctuation(String token) { return ".".equals(token) || "?".equals(token) || "!".equals(token); }

    private static String numberWords(long n) {
        if (n == 0) return DIGITS[0];
        if (n < 100000L) return belowLakh((int) n);
        long lakh = n / 100000L;
        long rest = n % 100000L;
        return numberWords(lakh) + "သိန်း" + (rest == 0 ? "" : belowLakh((int) rest));
    }

    private static String belowLakh(int n) {
        String digits = Integer.toString(n);
        List<Integer> nonzero = new ArrayList<>();
        List<Integer> places = new ArrayList<>();
        for (int i = 0; i < digits.length(); i++) {
            int d = digits.charAt(i) - '0';
            int place = digits.length() - 1 - i;
            if (d != 0) { nonzero.add(d); places.add(place); }
        }
        StringBuilder out = new StringBuilder();
        for (int j = 0; j < nonzero.size(); j++) {
            int d = nonzero.get(j), place = places.get(j);
            if (place == 0) { out.append(DIGITS[d]); continue; }
            String unit = j < nonzero.size() - 1 && place < CREAKY.length && !CREAKY[place].isEmpty()
                    ? CREAKY[place] : PLACE[place];
            if (!(d == 1 && place == 1 && j == 0)) out.append(DIGITS[d]);
            out.append(unit);
        }
        return out.toString();
    }

    private static String digitByDigit(String digits) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0) out.append(' ');
            out.append(DIGITS[digits.charAt(i) - '0']);
        }
        return out.toString();
    }

    private static int numberEnd(String text, int start) {
        int i = start, digits = 0;
        while (i < text.length() && isDigit(text.charAt(i))) { i++; digits++; }
        // Prefer comma-grouped thousands only when every following group has exactly 3 digits.
        if (digits >= 1 && digits <= 3) {
            int grouped = i;
            while (grouped < text.length() && text.charAt(grouped) == ',' && grouped + 3 < text.length()
                    && isDigit(text.charAt(grouped + 1)) && isDigit(text.charAt(grouped + 2)) && isDigit(text.charAt(grouped + 3))
                    && (grouped + 4 >= text.length() || !isDigit(text.charAt(grouped + 4)))) {
                grouped += 4;
            }
            if (grouped > i) return grouped;
        }
        return i;
    }

    private static String normalizeWaDigits(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (!isMyanmarDigit(c) && !(c == 'ဝ' && (i + 1 >= text.length() || !isWaMark(text.charAt(i + 1))))) {
                out.append(c); i++; continue;
            }
            int start = i;
            boolean hasMyanmarDigit = false;
            while (i < text.length()) {
                char next = text.charAt(i);
                if (isMyanmarDigit(next)) { hasMyanmarDigit = true; i++; }
                else if (next == 'ဝ' && (i + 1 >= text.length() || !isWaMark(text.charAt(i + 1)))) i++;
                else break;
            }
            for (int j = start; j < i; j++) out.append(text.charAt(j) == 'ဝ' && hasMyanmarDigit ? '၀' : text.charAt(j));
        }
        return out.toString();
    }

    private static String asciiDigits(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            out.append(c >= '၀' && c <= '၉' ? (char) ('0' + c - '၀') : c);
        }
        return out.toString();
    }

    private static String cleanNumberSpaces(String text) {
        StringBuilder out = new StringBuilder(text.length());
        boolean space = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ' ' || c == '\t') {
                if (!space) out.append(c);
                space = true;
            } else { out.append(c); space = false; }
        }
        int start = 0, end = out.length();
        while (start < end && Character.isWhitespace(out.charAt(start))) start++;
        while (end > start && Character.isWhitespace(out.charAt(end - 1))) end--;
        String result = out.substring(start, end);
        StringBuilder cleaned = new StringBuilder(result.length());
        for (int i = 0; i < result.length(); i++) {
            char c = result.charAt(i);
            if (c == ' ' && i + 1 < result.length() && ",.!?။၊".indexOf(result.charAt(i + 1)) >= 0) continue;
            cleaned.append(c);
        }
        return cleaned.toString();
    }

    private static int afterFractionEnd(String text, int start) {
        int i = start;
        while (i < text.length() && isDigit(text.charAt(i))) i++;
        return i;
    }

    private static int currencyEnd(String text, int start) {
        String[] currencies = {"MMK", "mmk", "Ks", "KS", "ks", "Kyats", "kyats", "Kyat", "kyat"};
        for (String currency : currencies) {
            if (!text.startsWith(currency, start)) continue;
            int end = start + currency.length();
            if (end == text.length() || !isAsciiWord(text.charAt(end))) return end;
        }
        return start;
    }

    private static List<NameToken> nameTokens(String text) {
        List<NameToken> out = new ArrayList<>();
        for (int i = 0; i < text.length();) {
            char c = text.charAt(i);
            boolean starts = c == 'U' && (i == 0 || !isWordChar(text.charAt(i - 1)))
                    && (i + 1 == text.length() || !isWordChar(text.charAt(i + 1)));
            if (starts) { out.add(new NameToken(i, i + 1, "U")); i++; continue; }
            if (c >= 'A' && c <= 'Z' && (i == 0 || !isWordChar(text.charAt(i - 1))) && i + 1 < text.length()
                    && text.charAt(i + 1) >= 'a' && text.charAt(i + 1) <= 'z') {
                int end = i + 2;
                while (end < text.length() && text.charAt(end) >= 'a' && text.charAt(end) <= 'z') end++;
                if (end == text.length() || !isWordChar(text.charAt(end))) out.add(new NameToken(i, end, text.substring(i, end)));
                i = end;
            } else i++;
        }
        return out;
    }

    private static boolean isWhitespaceOnly(String text, int start, int end) {
        for (int i = start; i < end; i++) if (!Character.isWhitespace(text.charAt(i))) return false;
        return true;
    }
    private static boolean isWordChar(char c) { return Character.isLetterOrDigit(c) || c == '_'; }
    private static String pair(String a, String b) { return a + '\u0000' + b; }

    private static boolean isConsonant(char c) { return c >= '\u1000' && c <= '\u1021'; }
    private static boolean isSyllableStart(char c) { return isConsonant(c) || c >= '\u1023' && c <= '\u1027' || c == '\u1029' || c == '\u102A'; }
    private static boolean isSyllableStart(String s) { return !s.isEmpty() && (isConsonant(s.charAt(0)) || INDEPENDENT.containsKey(s.substring(0, 1))); }
    private static boolean isMedial(char c) { return c >= '\u103B' && c <= '\u103E'; }
    private static boolean isMedialOrVowel(char c) { return isSyllableMark(c); }
    private static boolean isVowel(char c) { return c >= '\u102B' && c <= '\u1032' && c != '\u1033' && c != '\u1034' && c != '\u1035'; }
    private static boolean isSyllableMark(char c) {
        return c == '\u102B' || c == '\u102C' || c == '\u102D' || c == '\u102E' || c == '\u102F'
                || c == '\u1030' || c == '\u1031' || c == '\u1032' || c == '\u1036' || c == '\u1037'
                || c == '\u1038' || c == '\u103A' || isMedial(c);
    }
    private static boolean isDigit(char c) { return c >= '0' && c <= '9' || c >= '၀' && c <= '၉'; }
    private static boolean isMyanmarDigit(char c) { return c >= '၀' && c <= '၉'; }
    private static boolean isAsciiLetter(char c) { return c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z'; }
    private static boolean isAsciiWord(char c) { return isAsciiLetter(c) || c >= '0' && c <= '9' || c == '_'; }
    private static boolean isWaMark(char c) { return c >= '\u102B' && c <= '\u103E'; }
    private static boolean isLatinStart(String s, int i) { return s.charAt(i) >= 'A' && s.charAt(i) <= 'Z' || s.charAt(i) >= 'a' && s.charAt(i) <= 'z'; }

    private static String join(String[] parts, String separator) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < parts.length; i++) { if (i > 0) out.append(separator); out.append(parts[i]); }
        return out.toString();
    }
    private static BufferedReader utf8(InputStream stream) {
        if (stream == null) throw new IllegalArgumentException("missing Nara frontend asset stream");
        return new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    private static Map<String, String> onsetMap() {
        Map<String, String> m = new HashMap<>();
        String[] consonants = {"က", "ခ", "ဂ", "ဃ", "င", "စ", "ဆ", "ဇ", "ဈ", "ည", "ဉ", "ဋ", "ဌ", "ဍ", "ဎ", "ဏ", "တ", "ထ", "ဒ", "ဓ", "န", "ပ", "ဖ", "ဗ", "ဘ", "မ", "ယ", "ရ", "လ", "ဝ", "သ", "ဟ", "ဠ", "အ"};
        String[] sounds = {"k", "kʰ", "g", "g", "ŋ", "s", "sʰ", "z", "z", "ɲ", "ɲ", "t", "tʰ", "d", "d", "n", "t", "tʰ", "d", "d", "n", "p", "pʰ", "b", "b", "m", "j", "j", "l", "w", "θ", "h", "l", "ʔ"};
        for (int i = 0; i < consonants.length; i++) m.put(consonants[i], sounds[i]);
        return m;
    }
    private static Map<String, String[]> vowelMap() {
        Map<String, String[]> m = new HashMap<>();
        m.put("", new String[]{"a", "ˀ"}); m.put("ာ", new String[]{"a", "˧"});
        m.put("ိ", new String[]{"i", "ˀ"}); m.put("ီ", new String[]{"i", "˧"});
        m.put("ု", new String[]{"u", "ˀ"}); m.put("ူ", new String[]{"u", "˧"});
        m.put("ေ", new String[]{"e", "˧"}); m.put("ဲ", new String[]{"ɛ", "˥"});
        m.put("ော", new String[]{"ɔ", "˥"}); m.put("ို", new String[]{"o", "˧"});
        return m;
    }
    private static Map<String, String> closedRhymeMap() {
        Map<String, String> m = new HashMap<>();
        addRhyme(m, "", "F_K", "ɛʔ"); addRhyme(m, "", "F_S", "ɪʔ"); addRhyme(m, "", "F_T", "aʔ");
        addRhyme(m, "ိ", "F_T", "eɪʔ"); addRhyme(m, "ု", "F_T", "oʊʔ"); addRhyme(m, "ွ", "F_T", "ʊʔ");
        addRhyme(m, "ို", "F_K", "aɪʔ"); addRhyme(m, "ော", "F_K", "aʊʔ"); addRhyme(m, "ွ", "F_S", "ɪʔ");
        addRhyme(m, "ိ", "F_S", "ɪʔ"); addRhyme(m, "ု", "F_S", "ʊʔ");
        addRhyme(m, "", "F_NG", "ɪɴ"); addRhyme(m, "", "F_NY", "ɪɴ"); addRhyme(m, "", "F_N", "aɴ");
        addRhyme(m, "ာ", "F_T", "aʔ"); addRhyme(m, "ာ", "F_N", "aɴ"); addRhyme(m, "ေ", "F_T", "ɪʔ");
        addRhyme(m, "ု", "F_K", "oʊʔ"); addRhyme(m, "ာ", "F_NY", "ɪɴ"); addRhyme(m, "ိ", "F_K", "eɪʔ");
        addRhyme(m, "ိ", "F_NG", "eɪɴ"); addRhyme(m, "ို", "F_N", "aɪɴ"); addRhyme(m, "ိ", "F_N", "eɪɴ");
        addRhyme(m, "ု", "F_N", "oʊɴ"); addRhyme(m, "ွ", "F_N", "ʊɴ"); addRhyme(m, "ို", "F_NG", "aɪɴ");
        addRhyme(m, "ော", "F_NG", "aʊɴ");
        return m;
    }
    private static void addRhyme(Map<String, String> map, String vowel, String cls, String rhyme) { map.put(pair(vowel, cls), rhyme); }
    private static Map<String, String[]> rhymeSplitMap() {
        Map<String, String[]> m = new HashMap<>();
        split(m, "ɪɴ", "i", "ɴ"); split(m, "aɴ", "a", "ɴ"); split(m, "eɪɴ", "A", "ɴ"); split(m, "oʊɴ", "O", "ɴ");
        split(m, "ʊɴ", "u", "ɴ"); split(m, "aɪɴ", "I", "ɴ"); split(m, "aʊɴ", "W", "ɴ"); split(m, "ɪʔ", "i", "ʔ");
        split(m, "ʊʔ", "u", "ʔ"); split(m, "aʔ", "a", "ʔ"); split(m, "ɛʔ", "ɛ", "ʔ"); split(m, "eɪʔ", "A", "ʔ");
        split(m, "oʊʔ", "O", "ʔ"); split(m, "aɪʔ", "I", "ʔ"); split(m, "aʊʔ", "W", "ʔ");
        for (String vowel : new String[]{"a", "i", "u", "e", "ɛ", "ɔ", "o", "ə"}) split(m, vowel, vowel);
        return m;
    }
    private static void split(Map<String, String[]> map, String key, String... vals) { map.put(key, vals); }
    private static Map<String, String> symbolMap() {
        return mapOf("k", "k", "g", "ɡ", "ŋ", "ŋ", "s", "s", "z", "z", "ɲ", "ɲ", "t", "t", "d", "d", "n", "n", "p", "p", "b", "b", "m", "m",
                "j", "j", "r", "r", "l", "l", "w", "w", "θ", "θ", "ð", "ð", "h", "h", "ʔ", "ʔ", "ʃ", "ʃ", "f", "f",
                "kʰ", "kʰ", "sʰ", "sʰ", "tʰ", "tʰ", "pʰ", "pʰ", "tɕ", "ʧ", "tɕʰ", "ʧʰ", "dʑ", "ʤ", "m̥", "ʰm", "n̥", "ʰn",
                "ɲ̥", "ʰɲ", "ŋ̊", "ʰŋ", "l̥", "ʰl", "w̥", "w", "a", "a", "i", "i", "u", "u", "e", "e", "ɛ", "ɛ", "ɔ", "ɔ", "o", "o",
                "ə", "ə", "ɴ", "ɴ", "ʔfin", "ʔ", "eɪ", "A", "oʊ", "O", "aɪ", "I", "aʊ", "W", "˧", "→", "˥", "↗", "ˀ", "↓");
    }
    private static Map<String, String> nameMap() {
        return mapOf("ma", "ma→", "daw", "dɔ→", "ko", "ko→", "u", "ʔu↗", "tin", "tiɴ→", "shwe", "ʃwe→", "aung", "ʔaʊɴ→",
                "kyaw", "ʧɔ→", "zaw", "zɔ→", "hla", "ʰla→", "htet", "tʰɛʔ", "naing", "naɪɴ→", "thu", "θu→", "moe", "mo↗",
                "myat", "mjaʔ", "min", "miɴ→", "nyunt", "ɲʊɴ↓", "khin", "kʰiɴ→", "mya", "mja↗", "hnin", "ʰniɴ→", "su", "su→",
                "phyo", "pʰjo↗", "htun", "tʰʊɴ→", "tun", "tʊɴ→", "oo", "ʔu↗", "zin", "ziɴ→", "thet", "θɛʔ", "nay", "ne→", "lin", "liɴ→",
                "kaung", "kaʊɴ→", "shein", "ʃeɪɴ→", "hein", "heɪɴ→", "myo", "mjo↗", "thant", "θaɴ↓", "san", "saɴ↗", "win", "wɪɴ→",
                "may", "me→", "soe", "so↗", "ye", "jɛ↗", "wai", "we→", "thida", "θi→ də ɡa→");
    }
    private static Map<String, String> mapOf(String... pairs) {
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return map;
    }
    private static Set<String> setOf(String... values) {
        Set<String> set = new HashSet<>();
        Collections.addAll(set, values);
        return Collections.unmodifiableSet(set);
    }

    private static final class Token {
        final boolean phonetic;
        final String value;
        Token(boolean phonetic, String value) { this.phonetic = phonetic; this.value = value; }
    }
    private static final class NameToken {
        final int start, end;
        final String text;
        NameToken(int start, int end, String text) { this.start = start; this.end = end; this.text = text; }
    }
}
