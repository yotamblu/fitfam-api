package com.fitfam.api.nutrition;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Finding food names inside Hebrew text: the free-text pantry input and the preparation steps of a dish. */
final class HebrewText {

	/** one-letter words that are written joined to the next word (and, the, in, to, from, that) */
	private static final String PREFIX = "[והבלמש]{0,2}";

	private HebrewText() {
	}

	/** Lower-case, one spelling of the apostrophe, punctuation turned into spaces. */
	static String normalize(String text) {
		return text.toLowerCase()
				.replace('’', '\'').replace('׳', '\'').replace("'", "")
				.replaceAll("\\([^)]*\\)", " ")
				.replaceAll("[^\\p{L}\\p{N}%]+", " ")
				.trim();
	}

	/** The words people use for a food: its name (without the trailing remark or percentage) and its aliases. */
	static Set<String> terms(Food food) {
		Set<String> terms = new LinkedHashSet<>();
		for (String raw : concat(food.name(), food.aliases())) {
			for (String part : raw.split("/")) {
				String full = normalize(part);
				String bare = full.replaceAll("\\s*\\S*%", "").trim();
				add(terms, full);
				add(terms, bare);
			}
		}
		return terms;
	}

	private static void add(Set<String> terms, String term) {
		if (term.length() >= 2) {
			terms.add(term);
		}
	}

	private static List<String> concat(String first, List<String> rest) {
		List<String> all = new ArrayList<>();
		all.add(first);
		all.addAll(rest);
		return all;
	}

	/** Whether {@code term} appears in already normalised text as whole words, each possibly with a joined prefix. */
	static boolean contains(String normalizedText, String term) {
		// the article often sits inside a compound ("shibolet ha-shual"), so every word may carry a prefix
		String words = java.util.Arrays.stream(term.split(" ")).map(Pattern::quote)
				.collect(java.util.stream.Collectors.joining(" " + PREFIX));
		return Pattern.compile("(?<![\\p{L}\\p{N}])" + PREFIX + words + "(?![\\p{L}\\p{N}])")
				.matcher(normalizedText)
				.find();
	}
}
