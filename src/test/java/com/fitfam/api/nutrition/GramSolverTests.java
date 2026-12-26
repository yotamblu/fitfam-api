package com.fitfam.api.nutrition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.fitfam.api.nutrition.GramSolver.Item;
import com.fitfam.api.nutrition.GramSolver.Shortage;
import com.fitfam.api.nutrition.GramSolver.Solution;
import com.fitfam.api.nutrition.TargetCalculator.Goal;
import com.fitfam.api.nutrition.TargetCalculator.Targets;

class GramSolverTests {

	private static final double[] THREE_MEALS = { 0.3, 0.4, 0.3 };

	private static Targets targets(int kcal, int floor, int protein, int fat, int carbs) {
		return new Targets(Goal.MAINTAIN, floor, kcal, kcal, floor, false, protein, fat, 50, carbs);
	}

	// test values only, per 100 g
	private static Item egg(int meal) {
		return new Item(1, meal, 143, 12.6, 9.5, 0.7, 60, 180, 60);
	}

	private static Item bread(int meal) {
		return new Item(2, meal, 250, 10, 3, 45, 35, 140, 35);
	}

	private static Item cottage(int meal) {
		return new Item(3, meal, 97, 11, 5, 3, 50, 250, 5);
	}

	private static Item chicken(int meal) {
		return new Item(4, meal, 165, 31, 3.6, 0, 80, 300, 5);
	}

	private static Item rice(int meal) {
		return new Item(5, meal, 130, 2.7, 0.3, 28, 80, 400, 5);
	}

	private static Item oil(int meal) {
		return new Item(6, meal, 884, 0, 100, 0, 5, 30, 5);
	}

	private static Item tomato(int meal) {
		return new Item(7, meal, 18, 0.9, 0.2, 3.9, 80, 250, 10);
	}

	private static List<Item> ordinaryDay() {
		return List.of(egg(0), bread(0), cottage(0), tomato(0), chicken(1), rice(1), oil(1), tomato(1), cottage(2),
				bread(2), egg(2), oil(2));
	}

	@Test
	void reachesAnOrdinaryTargetWithRoundedAmounts() {
		Targets target = targets(2300, 1700, 140, 70, 270);
		List<Item> items = ordinaryDay();
		Solution s = GramSolver.solve(items, target, THREE_MEALS);

		assertThat(s.accepted()).isTrue();
		assertThat(s.shortage()).isNull();
		assertThat(s.totals().kcal()).isBetween(2185.0, 2415.0);
		assertThat(s.totals().protein()).isGreaterThanOrEqualTo(133);
		double kcal = 0;
		for (int i = 0; i < items.size(); i++) {
			Item item = items.get(i);
			double grams = s.grams().get(i);
			assertThat(grams).isBetween(item.minG(), item.maxG());
			assertThat(grams / item.stepG()).isCloseTo(Math.round(grams / item.stepG()), within(1e-9));
			kcal += grams * item.kcal() / 100;
		}
		// totals come from the rounded amounts
		assertThat(s.totals().kcal()).isCloseTo(kcal, within(1e-6));
	}

	@Test
	void saysHowMuchProteinIsReachableInsteadOfFakingIt() {
		List<Item> items = List.of(bread(0), tomato(0), rice(1), oil(1), bread(2), egg(2));
		Solution s = GramSolver.solve(items, targets(2000, 1500, 150, 60, 215), THREE_MEALS);

		assertThat(s.accepted()).isFalse();
		assertThat(s.shortage()).isEqualTo(Shortage.PROTEIN);
		assertThat(s.reachableProteinG()).isPositive().isLessThan(143);
	}

	@Test
	void reportsTooLittleAndTooMuchFood() {
		Solution little = GramSolver.solve(List.of(chicken(0), tomato(1), oil(2)),
				targets(3200, 1800, 80, 90, 500), THREE_MEALS);
		assertThat(little.shortage()).isEqualTo(Shortage.TOO_LITTLE_ENERGY);

		List<Item> many = new ArrayList<>();
		for (int meal = 0; meal < 3; meal++) {
			many.addAll(List.of(bread(meal), rice(meal), chicken(meal), egg(meal), oil(meal)));
		}
		Solution much = GramSolver.solve(many, targets(1200, 1200, 90, 50, 90), THREE_MEALS);
		assertThat(much.shortage()).isEqualTo(Shortage.TOO_MUCH_ENERGY);
		assertThat(much.accepted()).isFalse();
	}

	@Test
	void theToleranceNeverGoesBelowTheFloor() {
		Solution s = GramSolver.solve(ordinaryDay(), targets(1500, 1500, 100, 55, 150), THREE_MEALS);
		assertThat(s.accepted()).isTrue();
		assertThat(s.totals().kcal()).isGreaterThanOrEqualTo(1500);
	}

	@Test
	void rejectsLimitsThatHoldNoWholeUnit() {
		Item halfAnEgg = new Item(9, 0, 143, 12.6, 9.5, 0.7, 20, 40, 60);
		assertThatThrownBy(() -> GramSolver.solve(List.of(halfAnEgg), targets(2000, 1500, 100, 60, 200), THREE_MEALS))
				.isInstanceOf(IllegalArgumentException.class);
	}
}
