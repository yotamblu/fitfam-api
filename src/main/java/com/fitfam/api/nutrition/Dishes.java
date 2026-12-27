package com.fitfam.api.nutrition;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What is asked of the AI model and what is accepted back. The model only chooses dishes out of the allowed foods; it
 * never gives amounts or numbers, and nothing about the customer goes to it beyond the food list and the diet rules.
 */
public final class Dishes {

	public record Dish(String title, List<Food> foods, List<String> steps) {
	}

	/** {@code errors} empty means {@code dishes} is complete and valid. */
	public record Result(List<Dish> dishes, List<String> errors) {
	}

	private static final int MAX_ITEMS = 8;
	private static final int MAX_STEPS = 6;

	private Dishes() {
	}

	static String systemPrompt(int meals, boolean kosher, String goalWords) {
		return """
				You compose simple home meals in Hebrew from a fixed list of foods.
				Return exactly %d meals in the order of the day, each a dish a person would actually cook and eat.
				Use ONLY food ids from the list. Never give amounts, weights or calories.
				Each meal: a short Hebrew dish name, 1 to %d foods, and 1 to %d short preparation steps in Hebrew.
				The steps may mention only the foods of that meal (salt, pepper, water and spices from the list are fine
				when they are part of the meal). Never mention any other ingredient.
				Put a protein food in every main meal, and do not repeat the same dish.
				The day should suit this aim: %s.
				%s""".formatted(meals, MAX_ITEMS, MAX_STEPS, goalWords,
				kosher ? "Kosher: never put a meat food in the same meal as a dairy food or a fish food." : "");
	}

	static String foodList(List<Food> allowed, int mealsWanted, List<String> notTheseTitles) {
		StringBuilder text = new StringBuilder("Foods (id | name | group | kind):\n");
		for (Food f : allowed) {
			text.append(f.id()).append(" | ").append(f.name()).append(" | ")
					.append(f.group() == null ? "SEASONING" : f.group()).append(" | ").append(f.kosherType()).append('\n');
		}
		text.append("Meals wanted: ").append(mealsWanted).append('\n');
		if (!notTheseTitles.isEmpty()) {
			text.append("Do not propose these dishes again: ").append(String.join("; ", notTheseTitles)).append('\n');
		}
		return text.toString();
	}

	static ObjectNode schema(ObjectMapper mapper, int meals) {
		ObjectNode root = mapper.createObjectNode().put("type", "object");
		ObjectNode mealList = root.putObject("properties").putObject("meals").put("type", "array");
		mealList.put("minItems", meals).put("maxItems", meals);
		ObjectNode meal = mealList.putObject("items").put("type", "object");
		ObjectNode props = meal.putObject("properties");
		props.putObject("title").put("type", "string");
		ObjectNode foods = props.putObject("foodIds").put("type", "array");
		foods.putObject("items").put("type", "integer");
		ObjectNode steps = props.putObject("steps").put("type", "array");
		steps.putObject("items").put("type", "string");
		meal.putArray("required").add("title").add("foodIds").add("steps");
		root.putArray("required").add("meals");
		return root;
	}

	/**
	 * @param catalog every catalog food: the steps may not name any of them unless it is part of the meal
	 */
	static Result parse(ObjectMapper mapper, String json, int meals, List<Food> allowed, List<Food> catalog,
			boolean kosher) {
		List<String> errors = new ArrayList<>();
		List<Dish> dishes = new ArrayList<>();
		JsonNode root;
		try {
			root = mapper.readTree(json);
		}
		catch (RuntimeException e) {
			return new Result(List.of(), List.of("The answer was not valid JSON."));
		}
		JsonNode list = root.path("meals");
		if (!list.isArray() || list.size() != meals) {
			return new Result(List.of(), List.of("Exactly " + meals + " meals are required."));
		}
		Map<Long, Food> byId = new LinkedHashMap<>();
		allowed.forEach(f -> byId.put(f.id(), f));
		for (int i = 0; i < meals; i++) {
			JsonNode node = list.get(i);
			String where = "Meal " + (i + 1) + ": ";
			String title = node.path("title").isString() ? node.path("title").stringValue().trim() : "";
			if (title.isEmpty() || title.length() > 80) {
				errors.add(where + "needs a short title.");
			}
			List<Food> foods = new ArrayList<>();
			Set<Long> seen = new HashSet<>();
			for (JsonNode id : node.path("foodIds")) {
				Food food = id.isIntegralNumber() ? byId.get(id.longValue()) : null;
				if (food == null) {
					errors.add(where + "food id " + id + " is not in the list.");
				}
				else if (seen.add(food.id())) {
					foods.add(food);
				}
			}
			if (foods.stream().allMatch(Food::toTaste) || foods.size() > MAX_ITEMS) {
				errors.add(where + "needs 1 to " + MAX_ITEMS + " foods.");
			}
			if (kosher && foods.stream().anyMatch(f -> f.kosherType().equals("meat"))
					&& foods.stream().anyMatch(f -> f.kosherType().equals("dairy") || f.kosherType().equals("fish"))) {
				errors.add(where + "mixes meat with dairy or fish.");
			}
			List<String> steps = new ArrayList<>();
			for (JsonNode step : node.path("steps")) {
				if (step.isString() && !step.stringValue().isBlank()) {
					steps.add(step.stringValue().trim());
				}
			}
			if (steps.isEmpty() || steps.size() > MAX_STEPS || steps.stream().anyMatch(s -> s.length() > 250)) {
				errors.add(where + "needs 1 to " + MAX_STEPS + " short steps.");
			}
			for (String extra : foreignFoods(title + ". " + String.join(". ", steps), foods, catalog)) {
				errors.add(where + "the text mentions " + extra + ", which is not one of the meal's foods.");
			}
			dishes.add(new Dish(title, List.copyOf(foods), List.copyOf(steps)));
		}
		return new Result(errors.isEmpty() ? List.copyOf(dishes) : List.of(), List.copyOf(errors));
	}

	/** Catalog foods named in the text that the meal does not contain. */
	static List<String> foreignFoods(String text, List<Food> own, List<Food> catalog) {
		String normalized = HebrewText.normalize(text);
		Set<String> ownTerms = new HashSet<>();
		own.forEach(f -> ownTerms.addAll(HebrewText.terms(f)));
		List<String> found = new ArrayList<>();
		for (Food other : catalog) {
			if (own.contains(other) || other.toTaste()) {
				continue;
			}
			for (String term : HebrewText.terms(other)) {
				// a word that also describes one of the meal's own foods ("oil", "white") is not a foreign food
				if (ownTerms.stream().noneMatch(t -> t.contains(term)) && HebrewText.contains(normalized, term)
						&& !wordingOfOwn(term, other, own)) {
					found.add(term);
					break;
				}
			}
		}
		return found;
	}

	/**
	 * "hard-boiled eggs" in a meal that has eggs is the same food in other words. Only when the other entry carries no
	 * allergen and no kosher type that the meal's own food does not (soy milk is not a wording of milk).
	 */
	private static boolean wordingOfOwn(String term, Food other, List<Food> own) {
		return own.stream()
				.anyMatch(o -> o.kosherType().equals(other.kosherType()) && o.allergens().containsAll(other.allergens())
						&& o.allergens().containsAll(other.mayContain())
						&& HebrewText.terms(o).stream().anyMatch(t -> HebrewText.contains(term, t)));
	}
}
