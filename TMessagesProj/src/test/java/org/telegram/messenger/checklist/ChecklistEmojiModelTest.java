package org.telegram.messenger.checklist;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class ChecklistEmojiModelTest {
    private static final List<String> LABELS = Arrays.asList("-", "🥛", "✈️");

    @Test public void charactersMatchTrainingAndPadding() {
        long[] input = ChecklistEmojiModel.encode("  А, Ёж!  Z 0... ");
        assertArrayEquals(ChecklistEmojiModel.encode("а еж z 0"), input);
        assertEquals(72, input.length);
        assertArrayEquals(new long[]{1, 2, 1, 7, 8, 1, 59, 1, 60, 1, 0}, Arrays.copyOf(input, 11));
        assertNull(ChecklistEmojiModel.encode("11:45"));
        assertNull(ChecklistEmojiModel.encode("牛奶"));
        assertNull(ChecklistEmojiModel.encode("tea 牛奶"));
        String edge = new String(new char[70]).replace('\0', 'а');
        assertEquals(1, ChecklistEmojiModel.encode(edge)[71]);
        assertNull(ChecklistEmojiModel.encode(edge + "б"));
    }

    @Test public void existingEmojiAnywhereDisableSuggestions() {
        for (String item : Arrays.asList("🍞 хлеб", "молоко 🐄", "кофе☕", "❗Позвонить", "1️⃣ чай", "🇮🇹 пицца", "семья 👨‍👩‍👧‍👦")) {
            assertNull(item, ChecklistEmojiModel.encode(item));
        }
        assertTrue(ChecklistEmojiModel.isMarker("🥛"));
        assertTrue(ChecklistEmojiModel.isMarker("🛢️"));
        assertTrue(ChecklistEmojiModel.isMarker("☕"));
        assertFalse(ChecklistEmojiModel.isMarker("молоко"));
        assertFalse(ChecklistEmojiModel.isMarker("🍎сок"));
    }

    @Test public void confidenceAndUtf16LimitAreCheckedBeforeChangingTheOriginal() {
        String item = "Молоко!";
        float[] accept = {0, .99f, .01f};
        assertEquals("🥛 " + item, ChecklistEmojiModel.prefix(item, item.length() + 3, LABELS, accept));
        assertSame(item, ChecklistEmojiModel.prefix(item, item.length() + 2, LABELS, accept));
        assertSame(item, ChecklistEmojiModel.prefix(item, 100, LABELS, new float[]{.99f, .01f, 0}));
        assertSame(item, ChecklistEmojiModel.prefix(item, 100, LABELS, new float[]{.01f, .51f, .48f}));
        assertSame(item, ChecklistEmojiModel.prefix(item, 100, LABELS, new float[]{.01f, .99f}));
        assertSame(item, ChecklistEmojiModel.prefix(item, 100, LABELS, new float[]{0, Float.NaN, 0}));
    }
}
