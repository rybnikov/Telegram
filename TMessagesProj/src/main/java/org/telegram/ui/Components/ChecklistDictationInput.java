package org.telegram.ui.Components;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only suggests boundaries. The transcript stays editable and a numbered list always needs confirmation. */
final class ChecklistDictationInput {
    private static final String[] ORDINALS = {
        "перв", "втор", "трет", "четверт", "пят", "шест", "седьм", "восьм", "девят", "десят"
    };
    private static final Pattern MARKER = Pattern.compile("^([а-яА-ЯёЁ]+)(?:\\s*[:—–-])?\\s+(.+)$");
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Pattern CYRILLIC = Pattern.compile("[А-Яа-яЁё]");
    private static final Pattern MONTH = Pattern.compile(
        "января|февраля|марта|апреля|мая|июня|июля|августа|сентября|октября|ноября|декабря");
    private static final Pattern SEPARATOR = Pattern.compile("(?<=[,.;!?…])\\s+");

    static String append(String prefix, String text) {
        if (text.trim().isEmpty()) return prefix;
        if (prefix.isEmpty() || Character.isWhitespace(prefix.charAt(prefix.length() - 1))) return prefix + text;
        return prefix + " " + text;
    }

    static boolean isRussian(String text, String language) {
        return (language == null || "ru".equalsIgnoreCase(language)) && CYRILLIC.matcher(text).find();
    }

    static boolean multiline(String text) {
        return text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0;
    }

    static List<String> lines(String text) {
        List<String> items = new ArrayList<>();
        for (String line : text.split("[\\r\\n]+")) {
            String item = line.trim();
            if (!item.isEmpty()) items.add(item);
        }
        return items;
    }

    static final class Numbered {
        final List<String> withNumbers = new ArrayList<>(), withoutNumbers = new ArrayList<>();
    }

    // Speech recognition often changes «первое, второе…» to «первый, вторая…».
    // Require the whole sequence, starting at one, with a separator before every marker.
    static Numbered numbered(String text) {
        text = text.trim();
        if (!text.regionMatches(true, 0, "перв", 0, 4) || multiline(text)) return null;
        String[] parts = SEPARATOR.split(text, ORDINALS.length + 1);
        if (parts.length < 3 || parts.length > ORDINALS.length) return null;
        Numbered result = new Numbered();
        String first = null;
        boolean different = false;
        for (int i = 0; i < parts.length; i++) {
            int end = parts[i].length();
            while (end > 0 && ",.;!?…".indexOf(parts[i].charAt(end - 1)) >= 0) end--;
            String part = parts[i].substring(0, end).trim();
            Matcher marker = MARKER.matcher(part);
            if (!marker.matches()) return null;
            String number = marker.group(1).toLowerCase(Locale.ROOT).replace('ё', 'е');
            if (!number.startsWith(ORDINALS[i])) return null;
            String ending = number.substring(ORDINALS[i].length());
            if (!ending.matches(i == 2 ? "ий|ья|ье|ьей|ью|ьи" : "ый|ой|ая|ое|ые|ую")) return null;
            String item = marker.group(2).trim();
            Matcher word = WORD.matcher(item);
            if (!word.find()) return null;
            String head = word.group().toLowerCase(Locale.ROOT).replace('ё', 'е');
            if (head.equals("пункт") || MONTH.matcher(head).matches()) return null;
            if (first == null) first = head;
            else if (!first.equals(head)) different = true;
            result.withNumbers.add(part);
            result.withoutNumbers.add(item);
        }
        // "первый день, второй день, третий день" needs the ordinals.
        return different ? result : null;
    }
}
