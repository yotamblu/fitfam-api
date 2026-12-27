package com.fitfam.api.nutrition;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.fitfam.api.nutrition.Models.Item;
import com.fitfam.api.nutrition.Models.Meal;
import com.fitfam.api.nutrition.Models.Menu;
import com.fitfam.api.nutrition.Models.Profile;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * All SQL of the feature. Values are always bound. Every statement about a customer filters on that customer's id, so
 * nobody can reach another customer's rows by guessing an id.
 */
@Repository
public class NutritionStore {

	private final JdbcTemplate jdbc;
	private final ObjectMapper mapper;

	public NutritionStore(JdbcTemplate jdbc, ObjectMapper mapper) {
		this.jdbc = jdbc;
		this.mapper = mapper;
	}

	// ---- catalog ----

	/** Every active food, in the curated order (by id). */
	public List<Food> catalog() {
		Map<Long, List<String>> aliases = new HashMap<>();
		jdbc.query("select food_id, alias from food_aliases order by food_id, alias",
				rs -> {
					aliases.computeIfAbsent(rs.getLong("food_id"), k -> new ArrayList<>()).add(rs.getString("alias"));
				});
		return jdbc.query("""
				select f.*, coalesce(m.grams, 0) as measure_grams from foods f
				left join food_measures m on m.food_id = f.id and m.name_he = f.default_measure
				where f.active order by f.id
				""", (rs, i) -> new Food(rs.getLong("id"), rs.getString("name_he"), rs.getString("category"),
				rs.getString("role"), rs.getString("kosher_type"), rs.getBoolean("vegetarian"), rs.getBoolean("vegan"),
				rs.getBoolean("is_basic"), rs.getString("state"), rs.getDouble("kcal"), rs.getDouble("protein"),
				rs.getDouble("fat"), rs.getDouble("carbs"), strings(rs, "allergens"), strings(rs, "may_contain"),
				rs.getBoolean("reviewed"), rs.getString("default_measure"), rs.getDouble("measure_grams"),
				rs.getDouble("min_g"), rs.getDouble("max_g"), rs.getDouble("step_g"),
				aliases.getOrDefault(rs.getLong("id"), List.of())));
	}

	/** Autocomplete over names and aliases: contained text first, then similar spellings. */
	public List<Long> search(String query, int limit) {
		return jdbc.queryForList("""
				with names as (
				    select id as food_id, name_he as word from foods where active
				    union all
				    select a.food_id, a.alias from food_aliases a join foods f on f.id = a.food_id and f.active
				)
				select food_id from names
				where position(lower(?) in lower(word)) > 0 or word % ?
				group by food_id
				order by bool_or(position(lower(?) in lower(word)) = 1) desc, max(similarity(word, ?)) desc, food_id
				limit ?
				""", Long.class, query, query, query, query, limit);
	}

	// ---- consent, profile, training ----

	public boolean hasConsent(UUID userId, String version) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"select exists (select 1 from user_consents where user_id = ? and kind = 'nutrition' and version = ?)",
				Boolean.class, userId, version));
	}

	public void addConsent(UUID userId, String version) {
		jdbc.update("insert into user_consents (user_id, kind, version, details) values (?, 'nutrition', ?, '{}'::jsonb)",
				userId, version);
	}

	public Optional<Profile> profile(UUID userId) {
		return jdbc.query("select * from nutrition_profiles where user_id = ?",
				(rs, i) -> new Profile(rs.getString("sex"), rs.getInt("age"), rs.getInt("height_cm"),
						rs.getDouble("weight_kg"), rs.getString("activity"), rs.getString("diet"),
						rs.getBoolean("kosher"), List.copyOf(strings(rs, "allergens")), longs(rs, "excluded_basics"),
						rs.getString("goal"), (Integer) rs.getObject("meals_per_day")),
				userId).stream().findFirst();
	}

	public void saveProfile(UUID userId, Profile p) {
		jdbc.update("""
				insert into nutrition_profiles (user_id, sex, age, height_cm, weight_kg, activity, diet, kosher,
				    allergens, excluded_basics, goal, meals_per_day, declared_at)
				values (?, ?, ?, ?, ?, ?, ?, ?, ?::text[], ?::bigint[], ?, ?, now())
				on conflict (user_id) do update set sex = excluded.sex, age = excluded.age,
				    height_cm = excluded.height_cm, weight_kg = excluded.weight_kg, activity = excluded.activity,
				    diet = excluded.diet, kosher = excluded.kosher, allergens = excluded.allergens,
				    excluded_basics = excluded.excluded_basics, goal = excluded.goal,
				    meals_per_day = excluded.meals_per_day, declared_at = now(), updated_at = now()
				""", userId, p.sex(), p.age(), p.heightCm(), p.weightKg(), p.activity(), p.diet(), p.kosher(),
				literal(p.allergens()), literal(p.excludedBasics()), p.goal(), p.mealsPerDay());
	}

	public void saveChoices(UUID userId, String goal, int meals) {
		jdbc.update("update nutrition_profiles set goal = ?, meals_per_day = ?, updated_at = now() where user_id = ?",
				goal, meals, userId);
	}

	/** Average length of the workouts in the customer's current levels, when the coaches gave one. */
	public Optional<Integer> sessionMinutes(UUID userId) {
		return Optional.ofNullable(jdbc.queryForObject("""
				select round(avg(w.est_minutes))::int from enrollments e
				join workouts w on w.level_id = e.current_level_id and w.status = 'published'
				where e.user_id = ? and e.status = 'active'
				""", Integer.class, userId));
	}

	// ---- pantry and dislikes ----

	public Set<Long> pantry(UUID userId) {
		return new HashSet<>(jdbc.queryForList("select food_id from pantry_items where user_id = ?", Long.class, userId));
	}

	@Transactional
	public void replacePantry(UUID userId, Set<Long> foodIds) {
		jdbc.update("delete from pantry_items where user_id = ?", userId);
		for (Long id : foodIds) {
			jdbc.update("insert into pantry_items (user_id, food_id) values (?, ?)", userId, id);
		}
	}

	public void removeFromPantry(UUID userId, long foodId) {
		jdbc.update("delete from pantry_items where user_id = ? and food_id = ?", userId, foodId);
	}

	public Set<Long> dislikes(UUID userId) {
		return new HashSet<>(jdbc.queryForList("select food_id from food_dislikes where user_id = ?", Long.class, userId));
	}

	public void addDislike(UUID userId, long foodId) {
		jdbc.update("insert into food_dislikes (user_id, food_id) values (?, ?) on conflict do nothing", userId, foodId);
	}

	public void removeDislike(UUID userId, long foodId) {
		jdbc.update("delete from food_dislikes where user_id = ? and food_id = ?", userId, foodId);
	}

	@Transactional
	public void replaceDislikes(UUID userId, Set<Long> foodIds) {
		jdbc.update("delete from food_dislikes where user_id = ?", userId);
		for (Long id : foodIds) {
			jdbc.update("insert into food_dislikes (user_id, food_id) values (?, ?)", userId, id);
		}
	}

	public void saveExcludedBasics(UUID userId, List<Long> foodIds) {
		jdbc.update("update nutrition_profiles set excluded_basics = ?::bigint[], updated_at = now() where user_id = ?",
				literal(foodIds), userId);
	}

	public void addFoodRequest(UUID userId, String name) {
		jdbc.update("""
				insert into food_requests (user_id, name)
				select ?, ? where (select count(*) from food_requests
				    where user_id = ? and created_at > now() - interval '1 day') < 20
				""", userId, name, userId);
	}

	// ---- daily limit ----

	private static final String TODAY = "created_at >= date_trunc('day', now() at time zone 'Asia/Jerusalem') at time zone 'Asia/Jerusalem'";

	public int generationsToday(UUID userId) {
		Integer count = jdbc.queryForObject("select count(*) from nutrition_generations where user_id = ? and " + TODAY,
				Integer.class, userId);
		return count == null ? 0 : count;
	}

	/** Takes one of today's attempts; empty when none is left. */
	public Optional<UUID> reserveGeneration(UUID userId, int limit) {
		return jdbc.queryForList("insert into nutrition_generations (user_id) select ? where (select count(*) "
				+ "from nutrition_generations where user_id = ? and " + TODAY + ") < ? returning id",
				UUID.class, userId, userId, limit).stream().findFirst();
	}

	public void releaseGeneration(UUID id) {
		jdbc.update("delete from nutrition_generations where id = ?", id);
	}

	// ---- saved menus ----

	@Transactional
	public UUID insertMenu(UUID userId, Menu menu) {
		UUID id = jdbc.queryForObject("""
				insert into meal_plans (user_id, goal, target, totals, on_target)
				values (?, ?, ?::jsonb, ?::jsonb, ?) returning id
				""", UUID.class, userId, menu.goal(), mapper.writeValueAsString(menu.target()),
				mapper.writeValueAsString(menu.totals()), menu.onTarget());
		insertMeals(userId, id, menu.meals());
		// keep favorites and the latest few; older menus are not needed
		jdbc.update("""
				delete from meal_plans where user_id = ? and not favorite and id not in
				    (select id from meal_plans where user_id = ? order by created_at desc limit 10)
				""", userId, userId);
		return id;
	}

	@Transactional
	public void updateMenu(UUID userId, Menu menu) {
		int updated = jdbc.update("""
				update meal_plans set totals = ?::jsonb, on_target = ?, updated_at = now() where id = ? and user_id = ?
				""", mapper.writeValueAsString(menu.totals()), menu.onTarget(), menu.id(), userId);
		if (updated == 1) {
			jdbc.update("delete from meals where plan_id = ? and user_id = ?", menu.id(), userId);
			insertMeals(userId, menu.id(), menu.meals());
		}
	}

	private void insertMeals(UUID userId, UUID planId, List<Meal> meals) {
		for (int m = 0; m < meals.size(); m++) {
			Meal meal = meals.get(m);
			UUID mealId = jdbc.queryForObject("""
					insert into meals (plan_id, user_id, position, title_he, steps) values (?, ?, ?, ?, ?::jsonb)
					returning id
					""", UUID.class, planId, userId, m, meal.title(), mapper.writeValueAsString(meal.steps()));
			for (int i = 0; i < meal.items().size(); i++) {
				Item it = meal.items().get(i);
				jdbc.update("""
						insert into meal_items (meal_id, user_id, position, food_id, name_he, role, state, grams,
						    measure, kcal, protein, fat, carbs)
						values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
						""", mealId, userId, i, it.foodId(), it.name(), it.role(), it.state(), it.grams(), it.measure(),
						it.kcal(), it.protein(), it.fat(), it.carbs());
			}
		}
	}

	public Optional<Menu> menu(UUID userId, UUID planId) {
		return menus("where user_id = ? and id = ?", userId, planId).stream().findFirst();
	}

	public Optional<Menu> latestMenu(UUID userId) {
		return menus("where user_id = ? order by created_at desc limit 1", userId).stream().findFirst();
	}

	public List<Menu> favorites(UUID userId) {
		return menus("where user_id = ? and favorite order by created_at desc limit 50", userId);
	}

	public boolean setFavorite(UUID userId, UUID planId, boolean favorite) {
		return jdbc.update("update meal_plans set favorite = ? where id = ? and user_id = ?", favorite, planId,
				userId) == 1;
	}

	private List<Menu> menus(String where, Object... args) {
		return jdbc.query("""
				select id, goal, target::text as target, totals::text as totals, on_target, favorite,
				       created_at::text as created_at from meal_plans
				""" + where, (rs, i) -> new Menu((UUID) rs.getObject("id"), rs.getString("goal"),
				mapper.readValue(rs.getString("target"), TargetCalculator.Targets.class),
				mapper.readValue(rs.getString("totals"), GramSolver.Totals.class), rs.getBoolean("on_target"),
				rs.getBoolean("favorite"), rs.getString("created_at"), List.of()), args).stream()
				.map(menu -> new Menu(menu.id(), menu.goal(), menu.target(), menu.totals(), menu.onTarget(),
						menu.favorite(), menu.createdAt(), meals(menu.id())))
				.toList();
	}

	/** Meal rows are read completely before their items, so one request never holds two connections at once. */
	private List<Meal> meals(UUID planId) {
		record Row(UUID id, String title, List<String> steps) {
		}
		return jdbc.query("select id, title_he, steps::text as steps from meals where plan_id = ? order by position",
				(rs, i) -> new Row((UUID) rs.getObject("id"), rs.getString("title_he"),
						mapper.readValue(rs.getString("steps"), new TypeReference<List<String>>() {
						})),
				planId).stream().map(row -> new Meal(row.title(), row.steps(), items(row.id()))).toList();
	}

	private List<Item> items(UUID mealId) {
		return jdbc.query("select * from meal_items where meal_id = ? order by position",
				(rs, i) -> new Item((Long) rs.getObject("food_id"), rs.getString("name_he"), rs.getString("role"),
						rs.getString("state"), rs.getDouble("grams"), rs.getString("measure"), rs.getDouble("kcal"),
						rs.getDouble("protein"), rs.getDouble("fat"), rs.getDouble("carbs")),
				mealId);
	}

	// ---- arrays ----

	/** A PostgreSQL array literal; the values are fixed words or numbers, and still passed as one bound parameter. */
	private static String literal(List<?> values) {
		return values.stream().map(String::valueOf).collect(Collectors.joining(",", "{", "}"));
	}

	private static Set<String> strings(ResultSet rs, String column) throws SQLException {
		Array array = rs.getArray(column);
		return array == null ? Set.of() : Set.of((String[]) array.getArray());
	}

	private static List<Long> longs(ResultSet rs, String column) throws SQLException {
		Array array = rs.getArray(column);
		return array == null ? List.of() : List.of((Long[]) array.getArray());
	}
}
