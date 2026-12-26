package com.fitfam.api.nutrition;

import java.util.List;
import java.util.Set;

/** One catalog food. Nutrient values are per 100 g. */
public record Food(long id, String name, String category, String role, String kosherType, boolean vegetarian,
		boolean vegan, boolean basic, String state, double kcal, double protein, double fat, double carbs,
		Set<String> allergens, Set<String> mayContain, boolean reviewed, String defaultMeasure, double measureGrams,
		double minG, double maxG, double stepG, List<String> aliases) {

	/** Seasonings that are always "to taste" and never weighed. */
	public boolean toTaste() {
		return basic && role.equals("N");
	}

	/** Which of the meter's groups this food counts for, or null. */
	public String group() {
		return switch (role) {
			case "P" -> "PROTEIN";
			case "C" -> "CARB";
			case "V", "R" -> "PRODUCE";
			case "F" -> "FAT";
			default -> null;
		};
	}
}
