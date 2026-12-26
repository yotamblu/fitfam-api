package com.fitfam.api.nutrition;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Turns "I have eggs, cottage and rice" into catalog foods. Done here, not by an AI provider, so nothing the customer
 * types leaves the server. Nothing is added by this: the customer confirms the matches.
 */
public final class PantryTextParser {

	public record Parsed(List<Food> matches, List<String> unmatched) {
	}

	private static final Set<String> FILLER = Set.of("יש", "לי", "גם", "קצת", "כמה", "וגם", "ועוד", "עוד", "בבית", "במקרר",
			"אני", "ו", "את", "של", "עם");

	private record Term(String text, Food food, boolean alias) {
	}

	private PantryTextParser() {
	}

	public static Parsed parse(String text, List<Food> catalog) {
		List<Term> terms = new ArrayList<>();
		for (Food food : catalog) {
			Set<String> aliases = new LinkedHashSet<>();
			food.aliases().forEach(a -> aliases.add(HebrewText.normalize(a)));
			HebrewText.terms(food).forEach(t -> terms.add(new Term(t, food, aliases.contains(t))));
		}
		// longest first; for the same words the food that lists them as an alias wins over a mere variant
		terms.sort(Comparator.comparingInt((Term t) -> t.text().length()).reversed()
				.thenComparing(t -> t.alias() ? 0 : 1));

		List<Food> matches = new ArrayList<>();
		List<String> unmatched = new ArrayList<>();
		for (String piece : text.split("[,;.\\n]+")) {
			String rest = " " + HebrewText.normalize(piece) + " ";
			for (Term term : terms) {
				var matcher = Pattern.compile("(?<= )ו?" + Pattern.quote(term.text()) + "(?= )").matcher(rest);
				if (matcher.find()) {
					if (!matches.contains(term.food())) {
						matches.add(term.food());
					}
					rest = matcher.replaceAll("|");
				}
			}
			for (String left : rest.split("\\|")) {
				List<String> words = new ArrayList<>();
				for (String word : left.trim().split(" ")) {
					if (!word.isBlank() && !FILLER.contains(word)) {
						words.add(word);
					}
				}
				if (!words.isEmpty()) {
					unmatched.add(String.join(" ", words));
				}
			}
		}
		return new Parsed(List.copyOf(matches), List.copyOf(unmatched));
	}
}
