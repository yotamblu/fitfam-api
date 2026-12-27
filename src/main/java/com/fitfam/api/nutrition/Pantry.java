package com.fitfam.api.nutrition;

import static com.fitfam.api.nutrition.NutritionRules.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** Which foods a customer may be offered, and whether what they have is enough. Pure. */
public final class Pantry {

	/** {@code diet} is any, vegetarian or vegan. */
	public record Restrictions(String diet, boolean kosher, Set<String> allergens, Set<Long> disliked,
			Set<Long> excludedBasics) {
	}

	public record Missing(String group, int have, int need, List<Food> suggestions) {
	}

	public record Meter(boolean ready, List<Missing> missing) {
	}

	private Pantry() {
	}

	/** Allergy and diet rules. These are never relaxed, anywhere. */
	public static boolean suits(Food food, Restrictions r) {
		if (!r.allergens().isEmpty()) {
			if (!food.reviewed() || !Collections.disjoint(food.allergens(), r.allergens())
					|| !Collections.disjoint(food.mayContain(), r.allergens())) {
				return false;
			}
		}
		if (r.diet().equals("vegan") && !food.vegan()) {
			return false;
		}
		return !r.diet().equals("vegetarian") || food.vegetarian();
	}

	/** The pantry plus the basics not unchecked, minus everything the customer must not or will not eat. */
	public static List<Food> allowed(List<Food> catalog, Set<Long> pantry, Restrictions r) {
		return catalog.stream()
				.filter(f -> pantry.contains(f.id()) || (f.basic() && !r.excludedBasics().contains(f.id())))
				.filter(f -> !r.disliked().contains(f.id()))
				.filter(f -> suits(f, r))
				.toList();
	}

	public static Meter meter(List<Food> catalog, Set<Long> pantry, Restrictions r) {
		List<Food> allowed = allowed(catalog, pantry, r);
		List<Missing> missing = new ArrayList<>();
		check(missing, "PROTEIN", NEEDED_PROTEIN, catalog, allowed, r);
		check(missing, "CARB", NEEDED_CARB, catalog, allowed, r);
		check(missing, "PRODUCE", NEEDED_PRODUCE, catalog, allowed, r);
		check(missing, "FAT", NEEDED_FAT, catalog, allowed, r);
		return new Meter(missing.isEmpty(), List.copyOf(missing));
	}

	private static void check(List<Missing> missing, String group, int need, List<Food> catalog, List<Food> allowed,
			Restrictions r) {
		int have = (int) allowed.stream().filter(f -> group.equals(f.group())).count();
		if (have < need) {
			missing.add(new Missing(group, have, need, suggestions(group, catalog, allowed, r)));
		}
	}

	/** A few common foods of a group that suit the customer and are not in the pantry yet. */
	public static List<Food> suggestions(String group, List<Food> catalog, List<Food> allowed, Restrictions r) {
		// catalog order is the curated order: the everyday foods of each group come first
		List<Food> picked = new ArrayList<>();
		for (Food food : catalog) {
			if (picked.size() < SUGGESTIONS && group.equals(food.group()) && !allowed.contains(food)
					&& !r.disliked().contains(food.id()) && !food.basic() && suits(food, r)
					&& picked.stream().noneMatch(p -> sameThing(p.name(), food.name()))
					&& allowed.stream().noneMatch(p -> sameThing(p.name(), food.name()))) {
				picked.add(food);
			}
		}
		return List.copyOf(picked);
	}

	/** "egg" and "hard-boiled egg", or a cut raw and cooked, are one suggestion, not two. */
	private static boolean sameThing(String a, String b) {
		String x = a.replaceAll("\\s*\\(.*", "") + " ";
		String y = b.replaceAll("\\s*\\(.*", "") + " ";
		return x.startsWith(y) || y.startsWith(x);
	}
}
