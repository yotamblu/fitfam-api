package com.fitfam.api.nutrition;

import static com.fitfam.api.nutrition.NutritionRules.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.fitfam.api.auth.AuthenticatedUser;
import com.fitfam.api.fitbot.ChatModel;
import com.fitfam.api.legal.ConsentService;
import com.fitfam.api.nutrition.Models.Item;
import com.fitfam.api.nutrition.Models.Meal;
import com.fitfam.api.nutrition.Models.Menu;
import com.fitfam.api.nutrition.Models.Profile;
import com.fitfam.api.web.ApiException;

import tools.jackson.databind.ObjectMapper;

/**
 * Menu suggestions from what a customer has at home. The AI model only picks dishes; every amount and number is computed
 * here. No database transaction is held while the model works.
 */
@Service
public class NutritionService {

	/** The version of the consent text the web app shows before any body data is stored. */
	static final String CONSENT_VERSION = "2026-12-26";

	private static final Logger log = LoggerFactory.getLogger(NutritionService.class);
	private static final Set<String> ALLERGENS = Set.of("gluten", "milk", "egg", "fish", "soy", "peanut", "tree_nuts",
			"sesame", "mustard", "celery", "sulphite", "lupin", "fava");

	public record ProfileRequest(String sex, int age, int heightCm, double weightKg, String activity, String diet,
			boolean kosher, List<String> allergens, List<Long> excludedBasics, boolean declared) {
	}

	public record Overview(boolean available, boolean consent, String consentVersion, Profile profile,
			Map<String, TargetCalculator.Targets> targets, int remainingToday, int dailyLimit) {
	}

	public record FoodDto(long id, String name, String category, String role, boolean basic, String state) {
	}

	public record Basic(FoodDto food, boolean checked) {
	}

	public record Missing(String group, int have, int need, List<FoodDto> suggestions) {
	}

	public record PantryDto(List<FoodDto> items, List<Basic> basics, boolean ready, List<Missing> missing) {
	}

	public record ParseResult(List<FoodDto> matches, List<String> unmatched) {
	}

	/** Why the target was not reached; {@code reachableProteinG} only for a protein shortage. */
	public record ShortageDto(String kind, Integer reachableProteinG, int targetProteinG, List<FoodDto> suggestions) {
	}

	/** {@code menu} is null when even the closest menu would break the energy floor. */
	public record MenuResult(Menu menu, ShortageDto shortage) {
	}

	private final NutritionStore store;
	private final ChatModel model;
	private final ConsentService consents;
	private final ObjectMapper mapper;
	private final boolean enabled;
	private final boolean adminsOnly;
	private final int dailyLimit;

	public NutritionService(NutritionStore store, ChatModel model, ConsentService consents, ObjectMapper mapper,
			@Value("${app.nutrition.enabled:true}") boolean enabled,
			@Value("${app.nutrition.admins-only:true}") boolean adminsOnly,
			@Value("${app.nutrition.daily-menus:10}") int dailyLimit) {
		this.store = store;
		this.model = model;
		this.consents = consents;
		this.mapper = mapper;
		this.enabled = enabled;
		this.adminsOnly = adminsOnly;
		this.dailyLimit = dailyLimit;
	}

	// ---- access ----

	public boolean available(AuthenticatedUser user) {
		return enabled && model.configured() && (!adminsOnly || user.isAdmin());
	}

	private void requireAvailable(AuthenticatedUser user) {
		if (!available(user)) {
			throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "nutrition_unavailable");
		}
	}

	private void requireConsented(AuthenticatedUser user) {
		requireAvailable(user);
		consents.requireCurrent(user);
		if (!store.hasConsent(user.id(), CONSENT_VERSION)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "nutrition_consent_required");
		}
	}

	private Profile requireProfile(AuthenticatedUser user) {
		requireConsented(user);
		return store.profile(user.id())
				.orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "nutrition_profile_required"));
	}

	// ---- overview, consent, profile ----

	public Overview overview(AuthenticatedUser user) {
		if (!available(user)) {
			return new Overview(false, false, CONSENT_VERSION, null, Map.of(), 0, dailyLimit);
		}
		boolean consent = store.hasConsent(user.id(), CONSENT_VERSION);
		Profile profile = consent ? store.profile(user.id()).orElse(null) : null;
		Map<String, TargetCalculator.Targets> targets = new LinkedHashMap<>();
		if (profile != null) {
			for (TargetCalculator.Goal goal : TargetCalculator.Goal.values()) {
				targets(user.id(), profile, goal).ifPresent(t -> targets.put(word(goal), t));
			}
		}
		return new Overview(true, consent, CONSENT_VERSION, profile, targets,
				Math.max(0, dailyLimit - store.generationsToday(user.id())), dailyLimit);
	}

	public Overview consent(AuthenticatedUser user, String version) {
		requireAvailable(user);
		consents.requireCurrent(user);
		if (!CONSENT_VERSION.equals(version)) {
			throw new ApiException(HttpStatus.CONFLICT, "version_outdated");
		}
		if (!store.hasConsent(user.id(), CONSENT_VERSION)) {
			store.addConsent(user.id(), CONSENT_VERSION);
		}
		return overview(user);
	}

	public Overview saveProfile(AuthenticatedUser user, ProfileRequest r) {
		requireConsented(user);
		// under age: nothing about the body is stored and there are no energy targets
		if (r.age() < MIN_AGE) {
			throw new ApiException(HttpStatus.FORBIDDEN, "nutrition_age");
		}
		// which condition applies is never asked for or stored
		if (!r.declared()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "declaration_required");
		}
		List<String> allergens = r.allergens() == null ? List.of() : r.allergens().stream().distinct().sorted().toList();
		boolean valid = r.sex() != null && Set.of("male", "female").contains(r.sex()) && r.age() <= MAX_AGE
				&& r.heightCm() >= MIN_HEIGHT_CM && r.heightCm() <= MAX_HEIGHT_CM && r.weightKg() >= MIN_WEIGHT_KG
				&& r.weightKg() <= MAX_WEIGHT_KG && r.activity() != null
				&& Set.of("mostly_sitting", "on_feet", "physical").contains(r.activity()) && r.diet() != null
				&& Set.of("any", "vegetarian", "vegan").contains(r.diet()) && ALLERGENS.containsAll(allergens);
		if (!valid) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_profile");
		}
		Profile old = store.profile(user.id()).orElse(null);
		Set<Long> basics = store.catalog().stream().filter(Food::basic).map(Food::id).collect(Collectors.toSet());
		List<Long> excluded = r.excludedBasics() == null ? List.of()
				: r.excludedBasics().stream().filter(basics::contains).distinct().toList();
		store.saveProfile(user.id(),
				new Profile(r.sex(), r.age(), r.heightCm(), r.weightKg(), r.activity(), r.diet(), r.kosher(), allergens,
						excluded, old == null ? null : old.goal(), old == null ? null : old.mealsPerDay()));
		return overview(user);
	}

	private Optional<TargetCalculator.Targets> targets(UUID userId, Profile p, TargetCalculator.Goal goal) {
		var person = new TargetCalculator.Person(TargetCalculator.Sex.valueOf(p.sex().toUpperCase(Locale.ROOT)), p.age(),
				p.heightCm(), p.weightKg(), TargetCalculator.Activity.valueOf(p.activity().toUpperCase(Locale.ROOT)),
				DEFAULT_SESSIONS_PER_WEEK,
				Math.min(300, store.sessionMinutes(userId).orElse(DEFAULT_SESSION_MINUTES)));
		return TargetCalculator.calculate(person, goal);
	}

	// ---- foods and pantry ----

	public List<FoodDto> search(AuthenticatedUser user, String query, String category) {
		Profile profile = requireProfile(user);
		List<Food> catalog = store.catalog();
		Pantry.Restrictions r = restrictions(user.id(), profile);
		String q = query == null ? "" : query.trim();
		if (q.isEmpty()) {
			// the grid of common items: the curated order, one category or a first handful of each
			return catalog.stream().filter(f -> !f.basic() && Pantry.suits(f, r))
					.filter(f -> category == null || f.category().equals(category))
					.limit(category == null ? 60 : 100).map(NutritionService::dto).toList();
		}
		Map<Long, Food> byId = byId(catalog);
		return store.search(q.substring(0, Math.min(q.length(), 40)), 20).stream().map(byId::get)
				.filter(f -> f != null && Pantry.suits(f, r)).map(NutritionService::dto).toList();
	}

	public PantryDto pantry(AuthenticatedUser user) {
		Profile profile = requireProfile(user);
		return pantryDto(user.id(), profile, store.catalog());
	}

	public PantryDto savePantry(AuthenticatedUser user, List<Long> foodIds, List<Long> excludedBasics) {
		Profile profile = requireProfile(user);
		List<Food> catalog = store.catalog();
		Map<Long, Food> byId = byId(catalog);
		if (foodIds == null || foodIds.size() > 150 || !byId.keySet().containsAll(foodIds)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_pantry");
		}
		Set<Long> ids = foodIds.stream().filter(id -> !byId.get(id).basic())
				.collect(Collectors.toCollection(LinkedHashSet::new));
		store.replacePantry(user.id(), ids);
		if (excludedBasics != null) {
			store.saveExcludedBasics(user.id(), excludedBasics.stream()
					.filter(id -> id != null && byId.containsKey(id) && byId.get(id).basic()).distinct().toList());
			profile = requireProfile(user);
		}
		return pantryDto(user.id(), profile, catalog);
	}

	public ParseResult parse(AuthenticatedUser user, String text) {
		Profile profile = requireProfile(user);
		if (text == null || text.isBlank() || text.length() > 500) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_text");
		}
		Pantry.Restrictions r = restrictions(user.id(), profile);
		var parsed = PantryTextParser.parse(text, store.catalog());
		return new ParseResult(
				parsed.matches().stream().filter(f -> Pantry.suits(f, r)).map(NutritionService::dto).toList(),
				parsed.unmatched());
	}

	public List<FoodDto> dislikes(AuthenticatedUser user) {
		requireProfile(user);
		Set<Long> ids = store.dislikes(user.id());
		return store.catalog().stream().filter(f -> ids.contains(f.id())).map(NutritionService::dto).toList();
	}

	public List<FoodDto> saveDislikes(AuthenticatedUser user, List<Long> foodIds) {
		requireProfile(user);
		Map<Long, Food> byId = byId(store.catalog());
		if (foodIds == null || foodIds.size() > 150 || !byId.keySet().containsAll(foodIds)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request");
		}
		store.replaceDislikes(user.id(), new LinkedHashSet<>(foodIds));
		return dislikes(user);
	}

	public void requestFood(AuthenticatedUser user, String name) {
		requireConsented(user);
		String clean = name == null ? "" : name.trim();
		if (clean.isEmpty() || clean.length() > 80) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_text");
		}
		store.addFoodRequest(user.id(), clean);
	}

	private Pantry.Restrictions restrictions(UUID userId, Profile p) {
		return new Pantry.Restrictions(p.diet(), p.kosher(), Set.copyOf(p.allergens()), store.dislikes(userId),
				Set.copyOf(p.excludedBasics()));
	}

	private PantryDto pantryDto(UUID userId, Profile profile, List<Food> catalog) {
		Set<Long> pantry = store.pantry(userId);
		Pantry.Restrictions r = restrictions(userId, profile);
		Pantry.Meter meter = Pantry.meter(catalog, pantry, r);
		return new PantryDto(
				catalog.stream().filter(f -> pantry.contains(f.id())).map(NutritionService::dto).toList(),
				catalog.stream().filter(f -> f.basic() && Pantry.suits(f, r))
						.map(f -> new Basic(dto(f), !r.excludedBasics().contains(f.id()))).toList(),
				meter.ready(), meter.missing().stream().map(m -> new Missing(m.group(), m.have(), m.need(),
						m.suggestions().stream().map(NutritionService::dto).toList())).toList());
	}

	// ---- menus ----

	public MenuResult generate(AuthenticatedUser user, String goalWord, int mealCount) {
		Profile profile = requireProfile(user);
		TargetCalculator.Goal goal = goal(goalWord);
		if (mealCount < 3 || mealCount > 5) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_meals");
		}
		TargetCalculator.Targets target = targets(user.id(), profile, goal)
				.orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "nutrition_age"));
		List<Food> catalog = store.catalog();
		Pantry.Restrictions r = restrictions(user.id(), profile);
		Set<Long> pantry = store.pantry(user.id());
		if (!Pantry.meter(catalog, pantry, r).ready()) {
			throw new ApiException(HttpStatus.CONFLICT, "pantry_not_enough");
		}
		store.saveChoices(user.id(), word(goal), mealCount);
		List<String> avoid = store.latestMenu(user.id()).map(m -> m.meals().stream().map(Meal::title).toList())
				.orElse(List.of());
		List<Food> allowed = Pantry.allowed(catalog, pantry, r);

		Attempt best = withQuota(user.id(), () -> compose(allowed, catalog, target, mealCount, profile.kosher(), avoid,
				dishes -> solve(dishes, target, mealShares(mealCount))));
		Menu menu = new Menu(null, word(target.goal()), target, best.totals(), best.shortage() == null, false, null,
				best.meals());
		ShortageDto shortage = shortage(best, target, catalog, allowed, r);
		// the floor is never relaxed: a closest menu below it is not offered at all
		if (menu.totals().kcal() < target.floorKcal()) {
			return new MenuResult(null, shortage);
		}
		UUID id = store.insertMenu(user.id(), menu);
		return new MenuResult(store.menu(user.id(), id).orElse(menu), shortage);
	}

	/** Replaces one meal; the others keep their exact amounts. */
	public MenuResult swapMeal(AuthenticatedUser user, UUID planId, int position) {
		Profile profile = requireProfile(user);
		Menu menu = ownMenu(user.id(), planId, profile);
		if (position < 0 || position >= menu.meals().size()) {
			throw new ApiException(HttpStatus.NOT_FOUND, "not_found");
		}
		List<Food> catalog = store.catalog();
		Pantry.Restrictions r = restrictions(user.id(), profile);
		List<Food> allowed = Pantry.allowed(catalog, store.pantry(user.id()), r);
		if (allowed.stream().noneMatch(f -> !f.toTaste())) {
			throw new ApiException(HttpStatus.CONFLICT, "pantry_not_enough");
		}
		List<String> avoid = menu.meals().stream().map(Meal::title).toList();
		Attempt best = withQuota(user.id(), () -> compose(allowed, catalog, menu.target(), 1, profile.kosher(), avoid,
				dishes -> solveSwap(menu, position, dishes.get(0))));
		return saveChanged(user.id(), menu, best, catalog, allowed, r);
	}

	/** "Not this one" or "ran out": takes a food out of the menu and recomputes the amounts, without the AI model. */
	public MenuResult removeFood(AuthenticatedUser user, UUID planId, long foodId, String reason) {
		Profile profile = requireProfile(user);
		Menu menu = ownMenu(user.id(), planId, profile);
		if (reason == null || !Set.of("once", "never", "ran_out").contains(reason)
				|| menu.meals().stream().flatMap(m -> m.items().stream()).noneMatch(i -> is(i, foodId))) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request");
		}
		if (reason.equals("never")) {
			store.addDislike(user.id(), foodId);
		}
		if (reason.equals("ran_out")) {
			store.removeFromPantry(user.id(), foodId);
		}
		List<Food> catalog = store.catalog();
		Map<Long, Food> byId = byId(catalog);
		Food removed = byId.get(foodId);
		List<Meal> meals = new ArrayList<>();
		for (Meal meal : menu.meals()) {
			boolean had = meal.items().stream().anyMatch(i -> is(i, foodId));
			List<Item> items = meal.items().stream().filter(i -> !is(i, foodId)).toList();
			// a dish named after the food (oat porridge without oats) has to be replaced, not adjusted
			boolean inTitle = had && removed != null && HebrewText.terms(removed).stream()
					.anyMatch(t -> HebrewText.contains(HebrewText.normalize(meal.title()), t));
			if (inTitle || items.stream().allMatch(i -> i.grams() == 0)) {
				throw new ApiException(HttpStatus.CONFLICT, "meal_needs_swap");
			}
			// a preparation step must not go on naming what is no longer there
			List<String> steps = !had || removed == null ? meal.steps()
					: meal.steps().stream().filter(s -> HebrewText.terms(removed).stream()
							.noneMatch(t -> HebrewText.contains(HebrewText.normalize(s), t))).toList();
			meals.add(new Meal(meal.title(), steps, items));
		}
		double[] shares = mealShares(meals.size());
		List<GramSolver.Item> solver = new ArrayList<>();
		for (int m = 0; m < meals.size(); m++) {
			for (Item item : meals.get(m).items()) {
				if (item.grams() > 0) {
					Food food = item.foodId() == null ? null : byId.get(item.foodId());
					solver.add(food == null ? fixed(item, m) : input(food, m));
				}
			}
		}
		GramSolver.Solution solution = GramSolver.solve(solver, menu.target(), shares);
		if (solution.totals().kcal() < menu.target().floorKcal()) {
			throw new ApiException(HttpStatus.CONFLICT, "cannot_rebalance");
		}
		Attempt attempt = apply(meals, solution, byId, i -> i.grams() > 0);
		Pantry.Restrictions r = restrictions(user.id(), profile);
		return saveChanged(user.id(), menu, attempt, catalog, Pantry.allowed(catalog, store.pantry(user.id()), r), r);
	}

	public MenuResult latest(AuthenticatedUser user) {
		Profile profile = requireProfile(user);
		Pantry.Restrictions r = restrictions(user.id(), profile);
		Map<Long, Food> byId = byId(store.catalog());
		return new MenuResult(store.latestMenu(user.id()).filter(m -> stillSuits(m, byId, r)).orElse(null), null);
	}

	public List<Menu> favorites(AuthenticatedUser user) {
		Profile profile = requireProfile(user);
		Pantry.Restrictions r = restrictions(user.id(), profile);
		Map<Long, Food> byId = byId(store.catalog());
		return store.favorites(user.id()).stream().filter(m -> stillSuits(m, byId, r)).toList();
	}

	public void setFavorite(AuthenticatedUser user, UUID planId, boolean favorite) {
		requireConsented(user);
		if (!store.setFavorite(user.id(), planId, favorite)) {
			throw new ApiException(HttpStatus.NOT_FOUND, "not_found");
		}
	}

	/** A saved menu is not shown any more once it breaks the customer's current allergy or diet rules. */
	private static boolean stillSuits(Menu menu, Map<Long, Food> byId, Pantry.Restrictions r) {
		return menu.meals().stream().flatMap(m -> m.items().stream()).allMatch(i -> {
			Food food = i.foodId() == null ? null : byId.get(i.foodId());
			// a food that left the catalog cannot be checked, so it counts as unsafe for someone with allergies
			return food == null ? r.allergens().isEmpty() && r.diet().equals("any") : Pantry.suits(food, r);
		});
	}

	private Menu ownMenu(UUID userId, UUID planId, Profile profile) {
		Menu menu = store.menu(userId, planId)
				.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not_found"));
		if (!stillSuits(menu, byId(store.catalog()), restrictions(userId, profile))) {
			throw new ApiException(HttpStatus.CONFLICT, "menu_outdated");
		}
		return menu;
	}

	private MenuResult saveChanged(UUID userId, Menu old, Attempt attempt, List<Food> catalog, List<Food> allowed,
			Pantry.Restrictions r) {
		ShortageDto shortage = shortage(attempt, old.target(), catalog, allowed, r);
		if (attempt.totals().kcal() < old.target().floorKcal()) {
			return new MenuResult(old, shortage);
		}
		Menu changed = new Menu(old.id(), old.goal(), old.target(), attempt.totals(), attempt.shortage() == null,
				old.favorite(), old.createdAt(), attempt.meals());
		store.updateMenu(userId, changed);
		return new MenuResult(changed, shortage);
	}

	// ---- the model and the solver ----

	private record Attempt(List<Meal> meals, GramSolver.Totals totals, GramSolver.Shortage shortage,
			Integer reachableProteinG) {
	}

	private Attempt withQuota(UUID userId, java.util.function.Supplier<Attempt> work) {
		UUID reservation = store.reserveGeneration(userId, dailyLimit)
				.orElseThrow(() -> new ApiException(HttpStatus.TOO_MANY_REQUESTS, "daily_limit"));
		try {
			return work.get();
		}
		catch (RuntimeException e) {
			store.releaseGeneration(reservation);
			throw e;
		}
	}

	/** Asks for dishes, at most twice: the second time with what was wrong with the first answer. */
	private Attempt compose(List<Food> allowed, List<Food> catalog, TargetCalculator.Targets target, int meals,
			boolean kosher, List<String> avoid, Function<List<Dishes.Dish>, Attempt> solver) {
		String system = Dishes.systemPrompt(meals, kosher, switch (target.goal()) {
			case MASS -> "building muscle (filling meals)";
			case CUT -> "losing fat (high protein, plenty of vegetables)";
			case MAINTAIN -> "keeping weight";
		});
		String request = Dishes.foodList(allowed, meals, avoid);
		Attempt best = null;
		for (int tries = 0; tries < 2; tries++) {
			Dishes.Result result = Dishes.parse(mapper, ask(system, request, meals), meals, allowed, catalog, kosher);
			if (result.errors().isEmpty()) {
				Attempt attempt = solver.apply(result.dishes());
				if (attempt.shortage() == null) {
					return attempt;
				}
				if (best == null || distance(attempt, target) < distance(best, target)) {
					best = attempt;
				}
				request += "\nThe last answer could not reach the day's needs (" + attempt.shortage()
						+ "). Choose foods that fix this.";
			}
			else {
				log.info("Nutrition: model answer rejected ({} problems)", result.errors().size());
				log.debug("Nutrition: rejected because {}", result.errors());
				request += "\nThe last answer was rejected:\n- " + String.join("\n- ", result.errors());
			}
		}
		if (best == null) {
			throw new ApiException(HttpStatus.BAD_GATEWAY, "nutrition_failed");
		}
		return best;
	}

	private String ask(String system, String request, int meals) {
		try {
			return model.completeJson(system, request, Dishes.schema(mapper, meals), 3000).text();
		}
		catch (ApiException e) {
			// the model client reports in the assistant's words; the customer is using another screen
			String code = e.getStatus() == HttpStatus.TOO_MANY_REQUESTS ? "nutrition_busy" : "nutrition_failed";
			throw new ApiException(e.getStatus(), code);
		}
	}

	private static double distance(Attempt a, TargetCalculator.Targets t) {
		return Math.abs(a.totals().kcal() / t.kcal() - 1)
				+ Math.max(0, 1 - a.totals().protein() / Math.max(t.proteinG(), 1));
	}

	private Attempt solve(List<Dishes.Dish> dishes, TargetCalculator.Targets target, double[] shares) {
		List<GramSolver.Item> solver = new ArrayList<>();
		List<Meal> meals = new ArrayList<>();
		Map<Long, Food> byId = new LinkedHashMap<>();
		for (int m = 0; m < dishes.size(); m++) {
			Dishes.Dish dish = dishes.get(m);
			List<Item> items = new ArrayList<>();
			for (Food food : dish.foods()) {
				byId.put(food.id(), food);
				items.add(blank(food));
				if (!food.toTaste()) {
					solver.add(input(food, m));
				}
			}
			meals.add(new Meal(dish.title(), dish.steps(), items));
		}
		return apply(meals, GramSolver.solve(solver, target, shares), byId, i -> !byId.get(i.foodId()).toTaste());
	}

	private Attempt solveSwap(Menu menu, int position, Dishes.Dish dish) {
		List<GramSolver.Item> solver = new ArrayList<>();
		List<Meal> meals = new ArrayList<>(menu.meals());
		Map<Long, Food> byId = new LinkedHashMap<>();
		dish.foods().forEach(f -> byId.put(f.id(), f));
		meals.set(position, new Meal(dish.title(), dish.steps(), dish.foods().stream().map(this::blank).toList()));
		for (int m = 0; m < meals.size(); m++) {
			for (Item item : meals.get(m).items()) {
				if (m == position) {
					Food food = byId.get(item.foodId());
					if (!food.toTaste()) {
						solver.add(input(food, m));
					}
				}
				else if (item.grams() > 0) {
					solver.add(fixed(item, m));
				}
			}
		}
		GramSolver.Solution solution = GramSolver.solve(solver, menu.target(), mealShares(meals.size()));
		List<Meal> result = new ArrayList<>(menu.meals());
		int index = 0;
		for (int m = 0; m < meals.size(); m++) {
			if (m == position) {
				List<Item> items = new ArrayList<>();
				for (Item item : meals.get(m).items()) {
					Food food = byId.get(item.foodId());
					items.add(food.toTaste() ? item : weighed(food, solution.grams().get(index++)));
				}
				result.set(m, new Meal(dish.title(), dish.steps(), items));
			}
			else {
				index += (int) meals.get(m).items().stream().filter(i -> i.grams() > 0).count();
			}
		}
		return new Attempt(result, solution.totals(), solution.shortage(), solution.reachableProteinG());
	}

	/** Writes the solved grams into the items that took part in solving, in the same order. */
	private Attempt apply(List<Meal> meals, GramSolver.Solution solution, Map<Long, Food> byId,
			java.util.function.Predicate<Item> solved) {
		List<Meal> result = new ArrayList<>();
		int index = 0;
		for (Meal meal : meals) {
			List<Item> items = new ArrayList<>();
			for (Item item : meal.items()) {
				if (!solved.test(item)) {
					items.add(item);
					continue;
				}
				double grams = solution.grams().get(index++);
				Food food = item.foodId() == null ? null : byId.get(item.foodId());
				items.add(food == null ? item : weighed(food, grams));
			}
			result.add(new Meal(meal.title(), meal.steps(), items));
		}
		return new Attempt(result, solution.totals(), solution.shortage(), solution.reachableProteinG());
	}

	/** An item before solving; seasonings stay like this: no weight, "to taste". */
	private Item blank(Food food) {
		return new Item(food.id(), food.name(), food.role(), food.state(), food.toTaste() ? 0 : -1,
				food.toTaste() ? "לפי הטעם" : null, 0, 0, 0, 0);
	}

	private static Item weighed(Food f, double grams) {
		double factor = grams / 100;
		return new Item(f.id(), f.name(), f.role(), f.state(), grams, measure(f, grams), round(f.kcal() * factor),
				round(f.protein() * factor), round(f.fat() * factor), round(f.carbs() * factor));
	}

	/** The household measure in halves, for example "1.5 כוס"; null when it would be less than half. */
	static String measure(Food food, double grams) {
		if (food.defaultMeasure() == null || food.measureGrams() <= 0) {
			return null;
		}
		double halves = Math.round(grams / food.measureGrams() * 2) / 2.0;
		if (halves < 0.5) {
			return null;
		}
		String count = halves == Math.floor(halves) ? String.valueOf((long) halves) : String.valueOf(halves);
		return count + " × " + food.defaultMeasure();
	}

	private static GramSolver.Item input(Food f, int meal) {
		// a chosen ingredient is really used: at least one step of it
		double min = Math.max(f.minG(), f.stepG());
		return new GramSolver.Item(f.id(), meal, f.kcal(), f.protein(), f.fat(), f.carbs(), min,
				Math.max(f.maxG(), min), f.stepG());
	}

	/** An amount that must not change. */
	private static GramSolver.Item fixed(Item i, int meal) {
		double per100 = 100 / i.grams();
		return new GramSolver.Item(i.foodId() == null ? 0 : i.foodId(), meal, i.kcal() * per100, i.protein() * per100,
				i.fat() * per100, i.carbs() * per100, i.grams(), i.grams(), i.grams());
	}

	private static ShortageDto shortage(Attempt a, TargetCalculator.Targets target, List<Food> catalog,
			List<Food> allowed, Pantry.Restrictions r) {
		if (a.shortage() == null) {
			return null;
		}
		String group = switch (a.shortage()) {
			case PROTEIN -> "PROTEIN";
			case TOO_LITTLE_ENERGY -> "CARB";
			case FAT -> "FAT";
			default -> null;
		};
		List<FoodDto> suggestions = group == null ? List.of()
				: Pantry.suggestions(group, catalog, allowed, r).stream().map(NutritionService::dto).toList();
		return new ShortageDto(a.shortage().name().toLowerCase(Locale.ROOT), a.reachableProteinG(), target.proteinG(),
				suggestions);
	}

	// ---- small things ----

	private static TargetCalculator.Goal goal(String word) {
		for (TargetCalculator.Goal goal : TargetCalculator.Goal.values()) {
			if (word(goal).equals(word)) {
				return goal;
			}
		}
		throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_goal");
	}

	private static String word(TargetCalculator.Goal goal) {
		return goal.name().toLowerCase(Locale.ROOT);
	}

	private static boolean is(Item item, long foodId) {
		return item.foodId() != null && item.foodId() == foodId;
	}

	private static Map<Long, Food> byId(List<Food> catalog) {
		return catalog.stream().collect(Collectors.toMap(Food::id, Function.identity(), (a, b) -> a, LinkedHashMap::new));
	}

	private static FoodDto dto(Food f) {
		return new FoodDto(f.id(), f.name(), f.category(), f.role(), f.basic(), f.state());
	}

	private static double round(double value) {
		return Math.round(value * 10) / 10.0;
	}
}
