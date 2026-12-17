package org.telegram.ui.Components;

import static org.junit.Assert.*;

import org.junit.Test;
import org.telegram.messenger.checklist.ChecklistModel;

import java.util.Arrays;

public class ChecklistDictationInputTest {
    @Test public void speechCanChangeTheGenderOfEachOrdinal() {
        String text = "Первый рис, второй курица, третья приправа для плова, четвёртое — изюм...";
        ChecklistDictationInput.Numbered preview = ChecklistDictationInput.numbered(text);
        assertNotNull(preview);
        assertEquals(Arrays.asList("рис", "курица", "приправа для плова", "изюм"), preview.withoutNumbers);
        assertEquals(Arrays.asList("Первый рис", "второй курица", "третья приправа для плова", "четвёртое — изюм"),
                preview.withNumbers);
    }

    @Test public void numberedDraftKeepsNegationsNamesAndDecimals() {
        ChecklistDictationInput.Numbered preview = ChecklistDictationInput.numbered(
                "Первое — не звонить Оле. Второе: вода 1,5 л; Третье купить чай без сахара.");
        assertNotNull(preview);
        ChecklistModel.Draft draft = ChecklistModel.Draft.lines(preview.withoutNumbers, true);
        assertEquals(Arrays.asList("не звонить Оле", "вода 1,5 л", "купить чай без сахара"), draft.items);
        assertTrue(draft.review);
        assertTrue(draft.explicitItems);
        assertEquals("", draft.title);
    }

    @Test public void aPartialOrAmbiguousSequenceIsLeftToTheModel() {
        for (String text : Arrays.asList(
                "первый день, второй день, третий день",
                "первое мая, второе июля, третье августа",
                "первый этаж, вторая дверь",
                "первый чай, второй кофе, четвёртый сок",
                "первое хлеб, второе кофе, второе чай",
                "первый хлеб, второй кофе, третий чай, пятый компот",
                "первое хлеб, второе чай, третье",
                "первое молоко, второе чай, третье вода, лимон",
                "первый пункт купить хлеб, второй пункт помыть пол, третий пункт забрать почту",
                "первый сок второй хлеб третий молоко",
                "Купить первый том, второй том, третий том",
                "Первый чай,\nвторой кофе, третий сок")) {
            assertNull(text, ChecklistDictationInput.numbered(text));
        }
    }

    @Test public void allTenSpokenLabelsAndSentencePunctuationAreSupported() {
        ChecklistDictationInput.Numbered preview = ChecklistDictationInput.numbered(
                "Первое чай. Второе кофе. Третье хлеб, четвёртое рис, пятое изюм, шестое мёд, "
                        + "седьмое соль, восьмое вода, девятое сок, десятое молоко.");
        assertNotNull(preview);
        assertEquals(10, preview.withoutNumbers.size());
        assertEquals("молоко", preview.withoutNumbers.get(9));
    }

    @Test public void hardLineBreaksWinOverLanguageAndPunctuation() {
        String text = "  Не звонить, пока я в пути\r\n\r\n  Чай без сахара\n  USB-C 2 м  ";
        assertTrue(ChecklistDictationInput.multiline(text));
        assertEquals(Arrays.asList("Не звонить, пока я в пути", "Чай без сахара", "USB-C 2 м"),
                ChecklistDictationInput.lines(text));
        assertFalse(ChecklistDictationInput.multiline("йогурт, вода 1,5 л, молоко"));
        assertTrue(ChecklistDictationInput.isRussian(text, "RU"));
        assertTrue(ChecklistDictationInput.isRussian(text, null));
        assertFalse(ChecklistDictationInput.isRussian("перший день", "uk"));
        assertFalse(ChecklistDictationInput.isRussian("Green tea", null));
    }

    @Test public void successiveRecordingsRespectTheUsersTrailingLineBreak() {
        assertEquals("чай\nхлеб", ChecklistDictationInput.append("чай\n", "хлеб"));
        assertEquals("чай хлеб", ChecklistDictationInput.append("чай", "хлеб"));
        assertEquals("чай хлеб", ChecklistDictationInput.append("чай ", "хлеб"));
        assertEquals("чай", ChecklistDictationInput.append("", "чай"));
    }

    @Test public void anEmptyFinalRestoresOnlyThePrefix() {
        String prefix = "исходный пункт\n";
        assertEquals(prefix + "промежуточный текст", ChecklistDictationInput.append(prefix, "промежуточный текст"));
        assertEquals(prefix, ChecklistDictationInput.append(prefix, ""));
        assertEquals(prefix, ChecklistDictationInput.append(prefix, "  "));
        assertEquals("", ChecklistDictationInput.append("", ""));
    }
}
