package com.fitfam.api.nutrition;

import static com.fitfam.api.nutrition.Foods.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fitfam.api.auth.AuthenticatedUser;
import com.fitfam.api.fitbot.ChatModel;
import com.fitfam.api.legal.ConsentService;
import com.fitfam.api.nutrition.Models.Menu;
import com.fitfam.api.nutrition.Models.Profile;
import com.fitfam.api.web.ApiException;

import tools.jackson.databind.ObjectMapper;

class NutritionServiceTests {

	private final NutritionStore store = mock(NutritionStore.class);
	private final ChatModel model = mock(ChatModel.class);
	private final ConsentService consents = mock(ConsentService.class);
	private final NutritionService service = new NutritionService(store, model, consents, new ObjectMapper(), true, false, 10);
	private final AuthenticatedUser user = mock(AuthenticatedUser.class);
	private final UUID userId = UUID.randomUUID();
	private final UUID reservation = UUID.randomUUID();

	private static final String GOOD = """
			{"meals":[
			 {"title":"חביתה","foodIds":[1,5,6],"steps":["מטגנים ביצים בשמן","חותכים עגבניות"]},
			 {"title":"עוף ואורז","foodIds":[3,4,6],"steps":["צולים את העוף","מגישים עם אורז"]},
			 {"title":"קוטג' וירקות","foodIds":[2,5,4],"steps":["מערבבים קוטג' עם עגבניות"]}]}
			""";

	@BeforeEach
	void setUp() {
		when(user.id()).thenReturn(userId);
		when(model.configured()).thenReturn(true);
		when(store.hasConsent(eq(userId), any())).thenReturn(true);
		when(store.catalog()).thenReturn(ALL);
		when(store.profile(userId)).thenReturn(Optional.of(profile(List.of())));
		when(store.pantry(userId)).thenReturn(Set.of(1L, 2L, 3L, 4L, 5L, 6L));
		when(store.dislikes(userId)).thenReturn(Set.of());
		when(store.sessionMinutes(userId)).thenReturn(Optional.empty());
		when(store.latestMenu(userId)).thenReturn(Optional.empty());
		when(store.reserveGeneration(eq(userId), anyInt())).thenReturn(Optional.of(reservation));
		when(store.insertMenu(eq(userId), any())).thenReturn(UUID.randomUUID());
	}

	private static Profile profile(List<String> allergens) {
		return new Profile("male", 30, 178, 75, "mostly_sitting", "any", false, allergens, List.of(), null, null);
	}

	private void answers(String first, String... rest) {
		ChatModel.Reply[] more = java.util.Arrays.stream(rest).map(t -> new ChatModel.Reply(t, 0, 0, List.of()))
				.toArray(ChatModel.Reply[]::new);
		when(model.completeJson(any(), any(), any(), anyInt()))
				.thenReturn(new ChatModel.Reply(first, 0, 0, List.of()), more);
	}

	private static String code(Throwable e) {
		return ((ApiException) e).getCode();
	}

	@Test
	void theCodeSetsEveryAmountAndNumber() {
		answers(GOOD);
		var result = service.generate(user, "maintain", 3);

		assertThat(result.menu().meals()).hasSize(3);
		double kcal = result.menu().meals().stream().flatMap(m -> m.items().stream()).mapToDouble(Models.Item::kcal).sum();
		assertThat(kcal).isBetween(result.menu().totals().kcal() - 2, result.menu().totals().kcal() + 2);
		assertThat(result.menu().totals().kcal()).isGreaterThanOrEqualTo(result.menu().target().floorKcal());
		assertThat(result.menu().meals().get(0).items()).allSatisfy(i -> assertThat(i.grams()).isPositive());
		// nothing about the person goes to the model
		ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
		ArgumentCaptor<String> request = ArgumentCaptor.forClass(String.class);
		verify(model, org.mockito.Mockito.atLeastOnce()).completeJson(system.capture(), request.capture(), any(), anyInt());
		assertThat(system.getValue() + request.getValue()).doesNotContain("178").doesNotContain("75").doesNotContain("male");
	}

	@Test
	void anUnknownFoodIdIsRetriedOnceAndThenFailsCleanly() {
		String bad = GOOD.replace("[1,5,6]", "[99,5,6]");
		answers(bad, bad);
		assertThatThrownBy(() -> service.generate(user, "maintain", 3))
				.satisfies(e -> assertThat(code(e)).isEqualTo("nutrition_failed"));
		verify(model, times(2)).completeJson(any(), any(), any(), anyInt());
		verify(store).releaseGeneration(reservation);
		verify(store, never()).insertMenu(any(), any());
	}

	@Test
	void stepsNamingAFoodOutsideTheMealAndKosherMixesAreRejected() {
		var mapper = new ObjectMapper();
		String tuna = GOOD.replace("מגישים עם אורז", "מגישים עם טונה");
		assertThat(Dishes.parse(mapper, tuna, 3, ALL, ALL, false).errors()).singleElement().asString().contains("טונה");
		String mixed = GOOD.replace("[3,4,6]", "[3,4,2]");
		assertThat(Dishes.parse(mapper, mixed, 3, ALL, ALL, true).errors()).isNotEmpty();
		assertThat(Dishes.parse(mapper, GOOD, 3, ALL, ALL, true).errors()).isEmpty();
	}

	@Test
	void anAllergenIsNeverOfferedToTheModelOrAccepted() {
		when(store.profile(userId)).thenReturn(Optional.of(profile(List.of("egg"))));
		answers(GOOD, GOOD);
		assertThatThrownBy(() -> service.generate(user, "maintain", 3))
				.satisfies(e -> assertThat(code(e)).isEqualTo("nutrition_failed"));
		ArgumentCaptor<String> request = ArgumentCaptor.forClass(String.class);
		verify(model, times(2)).completeJson(any(), request.capture(), any(), anyInt());
		assertThat(request.getAllValues().get(0)).doesNotContain("1 | ביצה");
	}

	@Test
	void anImpossiblePantrySaysHowMuchProteinIsReachable() {
		when(store.pantry(userId)).thenReturn(Set.of(1L, 2L, 4L, 5L, 6L));
		List<Food> weak = List.of(
				food(1, "ביצה", "P", "parve", 143, 3, 9.5, 0.7, Set.of()),
				food(2, "קוטג' 3%", "P", "dairy", 77, 3, 3, 2, Set.of()), RICE, TOMATO, OIL);
		when(store.catalog()).thenReturn(weak);
		String dishes = GOOD.replace("[3,4,6]", "[1,4,6]").replace("צולים את העוף", "מטגנים ביצה");
		answers(dishes.replace("עוף ואורז", "ביצה ואורז"), dishes.replace("עוף ואורז", "ביצה ואורז"));
		var result = service.generate(user, "cut", 3);
		assertThat(result.shortage().kind()).isEqualTo("protein");
		assertThat(result.shortage().reachableProteinG()).isLessThan(result.shortage().targetProteinG());
		if (result.menu() != null) {
			assertThat(result.menu().onTarget()).isFalse();
		}
	}

	@Test
	void theDailyLimitStopsBeforeTheModelIsCalled() {
		when(store.reserveGeneration(eq(userId), anyInt())).thenReturn(Optional.empty());
		assertThatThrownBy(() -> service.generate(user, "maintain", 3))
				.satisfies(e -> assertThat(code(e)).isEqualTo("daily_limit"));
		verify(model, never()).completeJson(any(), any(), any(), anyInt());
	}

	@Test
	void aMinorGetsNothingStored() {
		var request = new NutritionService.ProfileRequest("female", 17, 165, 55, "on_feet", "any", false, List.of(),
				List.of(), true);
		assertThatThrownBy(() -> service.saveProfile(user, request))
				.satisfies(e -> assertThat(code(e)).isEqualTo("nutrition_age"));
		verify(store, never()).saveProfile(any(), any());
	}

	@Test
	void anotherCustomersMenuIsNotFound() {
		UUID theirs = UUID.randomUUID();
		when(store.menu(userId, theirs)).thenReturn(Optional.empty());
		assertThatThrownBy(() -> service.swapMeal(user, theirs, 0))
				.satisfies(e -> assertThat(code(e)).isEqualTo("not_found"));
		assertThatThrownBy(() -> service.removeFood(user, theirs, 1, "once"))
				.satisfies(e -> assertThat(code(e)).isEqualTo("not_found"));
		verify(store, never()).updateMenu(any(), any());
	}

	@Test
	void removingAFoodRebalancesWithoutTheModelAndSwappingKeepsTheOtherMeals() {
		answers(GOOD);
		Menu first = service.generate(user, "maintain", 3).menu() ;
		if (first == null) {
			throw new AssertionError("expected a menu");
		}
		ArgumentCaptor<Menu> saved = ArgumentCaptor.forClass(Menu.class);
		verify(store).insertMenu(eq(userId), saved.capture());
		Menu menu = saved.getValue();
		UUID id = UUID.randomUUID();
		Menu stored = new Menu(id, menu.goal(), menu.target(), menu.totals(), menu.onTarget(), false, "now", menu.meals());
		when(store.menu(userId, id)).thenReturn(Optional.of(stored));
		org.mockito.Mockito.clearInvocations(model);

		var removed = service.removeFood(user, id, 6, "never");
		verify(model, never()).completeJson(any(), any(), any(), anyInt());
		verify(store).addDislike(userId, 6);
		assertThat(removed.menu().meals()).allSatisfy(
				m -> assertThat(m.items()).noneMatch(i -> i.foodId() == 6));
		assertThat(removed.menu().meals().get(0).steps()).containsExactly("חותכים עגבניות");

		answers("{\"meals\":[{\"title\":\"סלט ביצים\",\"foodIds\":[1,5],\"steps\":[\"מבשלים ביצים\"]}]}");
		var swapped = service.swapMeal(user, id, 0);
		assertThat(swapped.menu().meals().get(0).title()).isEqualTo("סלט ביצים");
		assertThat(swapped.menu().meals().get(1)).isEqualTo(stored.meals().get(1));
		assertThat(swapped.menu().meals().get(2)).isEqualTo(stored.meals().get(2));
	}
}
