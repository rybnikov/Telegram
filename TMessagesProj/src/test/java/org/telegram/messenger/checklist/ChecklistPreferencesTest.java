package org.telegram.messenger.checklist;

import org.junit.Test;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class ChecklistPreferencesTest {
    @Test public void generatedEmojiDoNotBecomePartOfTheLearnedBoundary() {
        ChecklistPreferences prefs = new ChecklistPreferences("");
        assertTrue(prefs.learn("Покупки", Arrays.asList("🥛 молоко", "🫒 оливковое", "🧈 масло"),
            Arrays.asList("🥛 молоко", "🫒 оливковое масло")));
        assertEquals(Arrays.asList("молоко", "оливковое масло"),
            prefs.apply("Покупки", Arrays.asList("молоко", "оливковое", "масло")));
        assertEquals(Arrays.asList("🍎 яблоки", "хлеб 🥖"),
            prefs.apply("Покупки", Arrays.asList("🍎 яблоки", "хлеб 🥖")));
        assertFalse(prefs.learn("Покупки", Arrays.asList("☕ кофе", "🥛 молоко"),
            Arrays.asList("🍵 чай молоко")));
    }

    @Test public void learnedJoinSurvivesReloadAndIsScopedToTheListTitle() {
        ChecklistPreferences first = new ChecklistPreferences("");
        assertTrue(first.learn("Покупки", Arrays.asList("оливки", "зелёная", "фасоль"),
                Arrays.asList("оливки", "зелёная фасоль")));
        ChecklistPreferences next = new ChecklistPreferences(first.serialize());
        List<String> fresh = Arrays.asList("персики", "зелёная", "фасоль", "кабачки");
        assertEquals(Arrays.asList("персики", "зелёная фасоль", "кабачки"), next.apply("покупки", fresh));
        assertEquals(fresh, next.apply("другой список", fresh));
        assertFalse(first.serialize().contains("фасоль"));
    }

    @Test public void anOppositeConfirmedEditReversesAPreviousPreference() {
        List<String> separate = Arrays.asList("соль", "перец");
        List<String> together = Arrays.asList("соль перец");
        ChecklistPreferences prefs = new ChecklistPreferences("");
        assertTrue(prefs.learn("список", together, separate));
        assertEquals(separate, prefs.apply("список", together));
        assertTrue(prefs.learn("список", separate, together));
        assertEquals(together, prefs.apply("список", separate));
    }

    @Test public void contentChangesAndReordersSupplyNoBoundaryLabels() {
        ChecklistPreferences prefs = new ChecklistPreferences("");
        List<String> before = Arrays.asList("кофе", "без сахара");
        assertFalse(prefs.learn("магазин", before, Arrays.asList("кофе без сахара", "чай")));
        assertFalse(prefs.learn("магазин", before, Arrays.asList("без сахара", "кофе")));
        assertEquals("", prefs.serialize());
    }
}
