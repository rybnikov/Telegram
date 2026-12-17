package org.telegram.messenger.checklist;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only an unchanged sequence of words with edited item boundaries supplies training labels. */
public final class ChecklistPreferences {
    private static final Pattern WORD = Pattern.compile("[^\\s\\p{Z}]+");
    private static final int CAPACITY = 128;
    private final Map<String, Boolean> rules = new LinkedHashMap<>();

    public ChecklistPreferences(String stored) {
        for (String line : stored.split("\n")) {
            if (line.matches("[0-9a-f]{64}[01]") && rules.size() < CAPACITY) {
                rules.put(line.substring(0, 64), line.endsWith("1"));
            }
        }
    }

    private static final class Word {
        final String value, separator;
        final boolean first;
        Word(String value, String separator, boolean first) {
            this.value = value;
            this.separator = separator;
            this.first = first;
        }
    }

    private static List<Word> words(List<String> items, boolean learning) {
        List<Word> words = new ArrayList<>();
        for (String item : items) {
            Matcher m = WORD.matcher(item);
            int end = -1;
            while (m.find()) {
                // A merge may remove a generated emoji or leave it between the two words.
                // The saved boundary must still match the plain transcript on the next run.
                if (learning && ChecklistEmojiModel.isMarker(m.group())) continue;
                words.add(new Word(m.group(), end < 0 ? " " : item.substring(end, m.start()), end < 0));
                end = m.end();
            }
        }
        return words;
    }

    private static String key(String title, Word a, Word b) {
        String context = title.trim() + '\u0000' + a.value + '\u0000' + b.value;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(context.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            char[] hex = "0123456789abcdef".toCharArray(), result = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                result[i * 2] = hex[(digest[i] & 255) >>> 4];
                result[i * 2 + 1] = hex[digest[i] & 15];
            }
            return new String(result);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public boolean learn(String title, List<String> shown, List<String> confirmed) {
        List<Word> before = words(shown, true), after = words(confirmed, true);
        if (before.size() != after.size()) return false;
        for (int i = 0; i < before.size(); i++) {
            if (!before.get(i).value.equalsIgnoreCase(after.get(i).value)) return false;
        }
        boolean changed = false;
        for (int i = 1; i < before.size(); i++) {
            if (before.get(i).first == after.get(i).first) continue;
            String k = key(title, before.get(i - 1), before.get(i));
            rules.remove(k);
            rules.put(k, after.get(i).first);
            if (rules.size() > CAPACITY) rules.remove(rules.keySet().iterator().next());
            changed = true;
        }
        return changed;
    }

    public List<String> apply(String title, List<String> predicted) {
        if (rules.isEmpty()) return new ArrayList<>(predicted);
        List<Word> words = words(predicted, false);
        List<String> result = new ArrayList<>();
        StringBuilder item = new StringBuilder();
        for (int i = 0; i < words.size(); i++) {
            Word w = words.get(i);
            Boolean choice = i == 0 ? null : rules.get(key(title, words.get(i - 1), w));
            if (item.length() > 0) {
                if (choice == null ? w.first : choice) {
                    result.add(item.toString());
                    item.setLength(0);
                } else {
                    item.append(w.separator);
                }
            }
            item.append(w.value);
        }
        if (item.length() > 0) result.add(item.toString());
        return result;
    }

    public String serialize() {
        StringBuilder data = new StringBuilder();
        for (Map.Entry<String, Boolean> rule : rules.entrySet()) {
            data.append(rule.getKey()).append(rule.getValue() ? '1' : '0').append('\n');
        }
        return data.toString();
    }
}
