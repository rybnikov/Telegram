package org.telegram.messenger.checklist;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

public class ChecklistDraftTest {
    private static final int SKIP = 0, TITLE = 1, ITEM = 3, CONTINUE = 4, REVIEW = 5;

    private static ChecklistModel.Draft assemble(String text, int... labels) {
        Matcher words = Pattern.compile("\\S+").matcher(text);
        List<Integer> starts = new ArrayList<>(), ends = new ArrayList<>();
        while (words.find()) {
            starts.add(words.start());
            ends.add(words.end());
        }
        assertEquals(labels.length, starts.size());
        return ChecklistModel.assemble(text, starts, ends, labels);
    }

    @Test public void aMissingNegationTriggersReviewWithoutRewritingTheDraft() {
        ChecklistModel.Draft draft = assemble("Первое НЕ звонить до девяти", SKIP, SKIP, ITEM, CONTINUE, CONTINUE);
        assertEquals(Arrays.asList("звонить до девяти"), draft.items);
        assertTrue(draft.detachedNegation);
        assertFalse(draft.review);
        assertTrue(assemble("чай без сахара", ITEM, SKIP, CONTINUE).detachedNegation);
    }

    @Test public void separatingThePrefixAlsoNeedsConfirmation() {
        assertTrue(assemble("не звонить", ITEM, ITEM).detachedNegation);
        assertTrue(assemble("нельзя парковаться", TITLE, ITEM).detachedNegation);
        assertTrue(assemble("не звонить и не звонить", ITEM, CONTINUE, SKIP, SKIP, ITEM).detachedNegation);
    }

    @Test public void correctNegationsAndWholeCancellationsDoNotTriggerTheWarning() {
        ChecklistModel.Draft draft = assemble("Вечер не звонить чай без сахара", TITLE, ITEM, CONTINUE, ITEM, CONTINUE, CONTINUE);
        assertFalse(draft.detachedNegation);
        assertEquals("Вечер", draft.title);
        assertEquals(Arrays.asList("не звонить", "чай без сахара"), draft.items);
        assertFalse(assemble("не чай а кофе", SKIP, SKIP, SKIP, ITEM).detachedNegation);
        assertFalse(assemble("не , чай", SKIP, SKIP, ITEM).detachedNegation);
        assertFalse(assemble("неделя отпуск", TITLE, ITEM).detachedNegation);
    }

    @Test public void modelReviewAndSpansAcrossACorrectionArePreserved() {
        ChecklistModel.Draft draft = assemble("два ой три   яблока наверное", SKIP, SKIP, ITEM, CONTINUE, REVIEW);
        assertTrue(draft.review);
        assertFalse(draft.detachedNegation);
        assertEquals(Arrays.asList("три   яблока"), draft.items);
        assertEquals(Arrays.asList("заехать завтра"),
                assemble("заехать сегодня ой завтра", ITEM, SKIP, SKIP, CONTINUE).items);
    }
}
