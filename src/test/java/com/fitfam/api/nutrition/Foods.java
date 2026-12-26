package com.fitfam.api.nutrition;

import java.util.List;
import java.util.Set;

/** A tiny test catalog. The values are for tests only. */
final class Foods {

	static Food food(long id, String name, String role, String kosher, double kcal, double protein, double fat,
			double carbs, Set<String> allergens, String... aliases) {
		boolean vegetarian = !kosher.equals("meat") && !kosher.equals("fish");
		return new Food(id, name, "PROTEIN", role, kosher, vegetarian, vegetarian && !kosher.equals("dairy")
				&& !allergens.contains("egg"), false, "asis", kcal, protein, fat, carbs, allergens, Set.of(), true, null,
				0, 20, role.equals("F") ? 30 : role.equals("V") ? 250 : 350, 5, List.of(aliases));
	}

	static final Food EGG = food(1, "ביצה", "P", "parve", 143, 12.6, 9.5, 0.7, Set.of("egg"), "ביצים");
	static final Food COTTAGE = food(2, "קוטג' 3%", "P", "dairy", 77, 11, 3, 2, Set.of("milk"), "קוטג");
	static final Food CHICKEN = food(3, "חזה עוף", "P", "meat", 120, 22.5, 2.6, 0, Set.of(), "עוף");
	static final Food RICE = food(4, "אורז לבן מבושל", "C", "parve", 129, 2.7, 0.3, 28, Set.of(), "אורז");
	static final Food TOMATO = food(5, "עגבנייה", "V", "parve", 18, 0.9, 0.2, 3.9, Set.of(), "עגבניות");
	static final Food OIL = food(6, "שמן זית", "F", "parve", 884, 0, 100, 0, Set.of(), "שמן");
	static final Food TUNA = food(7, "טונה במים", "P", "fish", 86, 19, 1, 0, Set.of("fish"), "טונה");

	static final List<Food> ALL = List.of(EGG, COTTAGE, CHICKEN, RICE, TOMATO, OIL, TUNA);

	private Foods() {
	}
}
