package com.fitfam.api.nutrition;

import java.util.List;
import java.util.UUID;

/** What is stored and sent about a customer's profile and saved menus. */
public final class Models {

	public record Profile(String sex, int age, int heightCm, double weightKg, String activity, String diet,
			boolean kosher, List<String> allergens, List<Long> excludedBasics, String goal, Integer mealsPerDay) {
	}

	/** {@code foodId} is null when the food has since left the catalog; the saved values stay. */
	public record Item(Long foodId, String name, String role, String state, double grams, String measure, double kcal,
			double protein, double fat, double carbs) {
	}

	public record Meal(String title, List<String> steps, List<Item> items) {
	}

	/** {@code onTarget} false marks a closest menu that does not reach the target. */
	public record Menu(UUID id, String goal, TargetCalculator.Targets target, GramSolver.Totals totals,
			boolean onTarget, boolean favorite, String createdAt, List<Meal> meals) {
	}

	private Models() {
	}
}
