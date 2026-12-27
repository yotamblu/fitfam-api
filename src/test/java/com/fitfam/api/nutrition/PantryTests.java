package com.fitfam.api.nutrition;

import static com.fitfam.api.nutrition.Foods.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class PantryTests {

	private static final Set<Long> EVERYTHING = Set.of(1L, 2L, 3L, 4L, 5L, 6L, 7L);

	private static Pantry.Restrictions rules(String diet, Set<String> allergens, Set<Long> disliked) {
		return new Pantry.Restrictions(diet, false, allergens, disliked, Set.of());
	}

	@Test
	void allergensDietAndDislikesAreFilteredOut() {
		assertThat(Pantry.allowed(ALL, EVERYTHING, rules("any", Set.of("egg", "milk"), Set.of())))
				.doesNotContain(EGG, COTTAGE).contains(CHICKEN, TUNA);
		assertThat(Pantry.allowed(ALL, EVERYTHING, rules("vegetarian", Set.of(), Set.of())))
				.doesNotContain(CHICKEN, TUNA).contains(EGG, COTTAGE);
		assertThat(Pantry.allowed(ALL, EVERYTHING, rules("vegan", Set.of(), Set.of()))).containsExactly(RICE, TOMATO, OIL);
		assertThat(Pantry.allowed(ALL, EVERYTHING, rules("any", Set.of(), Set.of(3L)))).doesNotContain(CHICKEN);
	}

	@Test
	void mayContainAndUncheckedFoodsAreNeverOfferedToSomeoneWithAllergies() {
		Food bread = new Food(20, "לחם", "CARB", "C", "parve", true, true, false, "asis", 250, 9, 3, 45, Set.of("gluten"),
				Set.of("sesame"), true, null, 0, 25, 130, 5, List.of());
		Food unchecked = new Food(21, "ממרח", "PANTRY", "F", "parve", true, true, false, "asis", 300, 5, 20, 20, Set.of(),
				Set.of(), false, null, 0, 10, 30, 5, List.of());
		List<Food> catalog = List.of(bread, unchecked);
		assertThat(Pantry.allowed(catalog, Set.of(20L, 21L), rules("any", Set.of("sesame"), Set.of()))).isEmpty();
		assertThat(Pantry.allowed(catalog, Set.of(20L, 21L), rules("any", Set.of(), Set.of())))
				.containsExactly(bread, unchecked);
	}

	@Test
	void theMeterSaysWhatIsMissingAndSuggestsOnlySuitableFoods() {
		Pantry.Meter meter = Pantry.meter(ALL, Set.of(4L, 5L), rules("vegetarian", Set.of("egg"), Set.of()));
		assertThat(meter.ready()).isFalse();
		assertThat(meter.missing()).extracting(Pantry.Missing::group).containsExactly("PROTEIN", "FAT");
		assertThat(meter.missing().get(0).suggestions()).containsExactly(COTTAGE);
		assertThat(Pantry.meter(ALL, Set.of(1L, 2L, 4L, 5L, 6L), rules("any", Set.of(), Set.of())).ready()).isTrue();
	}

	@Test
	void aFoodIsFoundInATextEvenWithTheArticleInsideItsName() {
		assertThat(HebrewText.contains(HebrewText.normalize("לבשל את שיבולת השועל"), "שיבולת שועל")).isTrue();
		assertThat(HebrewText.contains(HebrewText.normalize("מגישים עם האורז"), "אורז")).isTrue();
		assertThat(HebrewText.contains(HebrewText.normalize("מתוק"), "תות")).isFalse();
	}

	@Test
	void anotherWordingOfAMealsOwnFoodIsNotAForeignFood() {
		Food boiled = food(30, "ביצה קשה", "P", "parve", 155, 13, 11, 1, Set.of("egg"), "ביצים קשות");
		Food soyMilk = food(31, "חלב סויה", "P", "parve", 40, 3, 2, 2, Set.of("soy"));
		Food milk = food(32, "חלב", "P", "dairy", 50, 3, 2, 5, Set.of("milk"));
		List<Food> catalog = List.of(EGG, boiled, milk, soyMilk);
		assertThat(Dishes.foreignFoods("קוצצים ביצים קשות", List.of(EGG), catalog)).isEmpty();
		assertThat(Dishes.foreignFoods("מוסיפים חלב סויה", List.of(milk), catalog)).containsExactly("חלב סויה");
	}

	@Test
	void freeTextIsMatchedAndUnknownWordsAreShown() {
		var parsed = PantryTextParser.parse("יש לי ביצים, קוטג׳, אורז ועגבניות. וגם שוקו", ALL);
		assertThat(parsed.matches()).containsExactlyInAnyOrder(EGG, COTTAGE, RICE, TOMATO);
		assertThat(parsed.unmatched()).containsExactly("שוקו");
	}
}
