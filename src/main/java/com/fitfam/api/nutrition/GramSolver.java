package com.fitfam.api.nutrition;

import static com.fitfam.api.nutrition.NutritionRules.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Chooses the grams of every ingredient of a day's menu. The dishes are given; this only sets amounts, each within the
 * food's own minimum and maximum, then rounds to practical steps and computes all totals from the rounded amounts.
 *
 * <p>
 * The problem is a small bounded least squares (a few dozen variables), solved by coordinate descent in plain Java.
 */
public final class GramSolver {

	/**
	 * One ingredient of one meal. Nutrient values are per 100 g. The result is a multiple of {@code stepG} (5 g, or the
	 * weight of one whole unit such as an egg) between {@code minG} and {@code maxG}.
	 */
	public record Item(long foodId, int meal, double kcal, double protein, double fat, double carbs, double minG,
			double maxG, double stepG) {
	}

	public record Totals(double kcal, double protein, double fat, double carbs) {

		private double[] asArray() {
			return new double[] { kcal, protein, fat, carbs };
		}
	}

	public enum Shortage {
		/** not enough protein can be reached within the energy target */
		PROTEIN,
		/** even the largest portions stay below the energy target */
		TOO_LITTLE_ENERGY,
		/** even the smallest portions go above the energy target */
		TOO_MUCH_ENERGY,
		/** not enough fat */
		FAT,
		/** each value alone is reachable, but not all together */
		BALANCE
	}

	/**
	 * @param grams per item, in the order given
	 * @param shortage null when the menu is accepted
	 * @param reachableProteinG for {@link Shortage#PROTEIN}: the most these ingredients can give within the energy limit
	 */
	public record Solution(List<Double> grams, Totals totals, boolean accepted, Shortage shortage,
			Integer reachableProteinG) {
	}

	private static final double W_KCAL = 100;
	private static final double W_PROTEIN_SHORT = 100;
	private static final double W_PROTEIN_OVER = 4;
	private static final double W_FAT_SHORT = 40;
	private static final double W_FAT = 2;
	private static final double W_CARBS = 2;
	private static final double W_MEAL_SHARE = 2;
	private static final double W_PORTION = 0.05;
	private static final int SWEEPS = 400;

	private final Item[] items;
	private final TargetCalculator.Targets targets;
	private final double[] mealShares;
	private final double[] low;
	private final double[] high;

	private GramSolver(List<Item> list, TargetCalculator.Targets targets, double[] mealShares) {
		this.items = list.toArray(Item[]::new);
		this.targets = targets;
		this.mealShares = mealShares;
		low = new double[items.length];
		high = new double[items.length];
		for (int i = 0; i < items.length; i++) {
			Item it = items[i];
			if (!(it.stepG() > 0) || !(it.minG() >= 0) || it.maxG() < it.minG() || it.meal() < 0
					|| it.meal() >= mealShares.length) {
				throw new IllegalArgumentException("bad item " + it.foodId());
			}
			low[i] = Math.ceil(it.minG() / it.stepG() - 1e-9) * it.stepG();
			high[i] = Math.floor(it.maxG() / it.stepG() + 1e-9) * it.stepG();
			if (high[i] < low[i]) {
				throw new IllegalArgumentException("no whole step inside the limits of " + it.foodId());
			}
		}
	}

	/** @param mealShares the wanted part of the day's energy for each meal, adding up to 1 */
	public static Solution solve(List<Item> items, TargetCalculator.Targets targets, double[] mealShares) {
		if (items.isEmpty()) {
			throw new IllegalArgumentException("no items");
		}
		return new GramSolver(items, targets, mealShares).run();
	}

	private Solution run() {
		double[] grams = new double[items.length];
		for (int i = 0; i < grams.length; i++) {
			grams[i] = (low[i] + high[i]) / 2;
		}
		descend(grams);
		for (int i = 0; i < grams.length; i++) {
			grams[i] = clamp(Math.round(grams[i] / items[i].stepG()) * items[i].stepG(), i);
		}
		nudge(grams);

		Totals totals = totals(grams);
		Shortage shortage = null;
		Integer reachable = null;
		if (!accepted(totals)) {
			double[] minimum = totals(low).asArray();
			double[] maximum = totals(high).asArray();
			double mostProtein = mostProtein();
			if (minimum[0] > targets.kcal() * (1 + KCAL_TOLERANCE)) {
				shortage = Shortage.TOO_MUCH_ENERGY;
			}
			else if (mostProtein < targets.proteinG() * MIN_PROTEIN_SHARE) {
				shortage = Shortage.PROTEIN;
				reachable = (int) Math.floor(mostProtein);
			}
			else if (maximum[0] < lowestKcal()) {
				shortage = Shortage.TOO_LITTLE_ENERGY;
			}
			else if (maximum[2] < targets.minFatG() * MIN_FAT_SHARE) {
				shortage = Shortage.FAT;
			}
			else {
				shortage = Shortage.BALANCE;
			}
		}
		List<Double> result = new ArrayList<>(grams.length);
		for (double g : grams) {
			result.add(g);
		}
		return new Solution(List.copyOf(result), totals, shortage == null, shortage, reachable);
	}

	/** the energy floor is absolute: the tolerance never goes below it */
	private double lowestKcal() {
		return Math.max(targets.floorKcal(), targets.kcal() * (1 - KCAL_TOLERANCE));
	}

	private boolean accepted(Totals t) {
		return t.kcal() >= lowestKcal() && t.kcal() <= targets.kcal() * (1 + KCAL_TOLERANCE)
				&& t.protein() >= targets.proteinG() * MIN_PROTEIN_SHARE
				&& t.fat() >= targets.minFatG() * MIN_FAT_SHARE;
	}

	/** The most protein these items can give without passing the energy limit (fractional knapsack). */
	private double mostProtein() {
		Totals base = totals(low);
		double room = targets.kcal() * (1 + KCAL_TOLERANCE) - base.kcal();
		double protein = base.protein();
		List<Integer> order = new ArrayList<>();
		for (int i = 0; i < items.length; i++) {
			order.add(i);
		}
		order.sort(Comparator.comparingDouble((Integer i) -> items[i].protein() / Math.max(items[i].kcal(), 1e-6))
				.reversed());
		for (int i : order) {
			double extra = high[i] - low[i];
			double kcal = extra * items[i].kcal() / 100;
			double share = kcal <= 0 ? 1 : Math.max(0, Math.min(1, room / kcal));
			protein += share * extra * items[i].protein() / 100;
			room -= share * kcal;
		}
		return protein;
	}

	/** Coordinate descent. Each step uses an upper bound of the curvature, so the objective never goes up. */
	private void descend(double[] grams) {
		for (int sweep = 0; sweep < SWEEPS; sweep++) {
			double moved = 0;
			for (int i = 0; i < items.length; i++) {
				if (high[i] == low[i]) {
					grams[i] = low[i];
					continue;
				}
				double[] mealKcal = mealKcal(grams);
				Totals t = totals(grams);
				Item it = items[i];
				double k = it.kcal() / 100 / targets.kcal();
				double p = it.protein() / 100 / Math.max(targets.proteinG(), 1);
				double f = it.fat() / 100 / Math.max(targets.fatG(), 1);
				double c = it.carbs() / 100 / Math.max(targets.carbsG(), 1);
				double mealTarget = Math.max(mealShares[it.meal()] * targets.kcal(), 1);
				double m = it.kcal() / 100 / mealTarget;
				double portion = 1 / (high[i] - low[i]);

				double proteinGap = t.protein() / Math.max(targets.proteinG(), 1) - 1;
				double fatShort = Math.min(0, (t.fat() - targets.minFatG()) / Math.max(targets.fatG(), 1));
				double gradient = W_KCAL * (t.kcal() / targets.kcal() - 1) * k
						+ (proteinGap < 0 ? W_PROTEIN_SHORT : W_PROTEIN_OVER) * proteinGap * p
						+ W_FAT_SHORT * fatShort * f
						+ W_FAT * (t.fat() / Math.max(targets.fatG(), 1) - 1) * f
						+ W_CARBS * (t.carbs() / Math.max(targets.carbsG(), 1) - 1) * c
						+ W_MEAL_SHARE * (mealKcal[it.meal()] / mealTarget - 1) * m
						+ W_PORTION * (grams[i] - (low[i] + high[i]) / 2) * portion * portion;
				double curvature = W_KCAL * k * k + W_PROTEIN_SHORT * p * p + (W_FAT_SHORT + W_FAT) * f * f
						+ W_CARBS * c * c + W_MEAL_SHARE * m * m + W_PORTION * portion * portion;

				double next = clamp(grams[i] - gradient / curvature, i);
				moved = Math.max(moved, Math.abs(next - grams[i]));
				grams[i] = next;
			}
			if (moved < 0.01) {
				return;
			}
		}
	}

	/** Rounding can push a total just outside the limits; try single steps while they help. */
	private void nudge(double[] grams) {
		double best = score(grams);
		for (int round = 0; round < 500; round++) {
			int bestItem = -1;
			double bestValue = 0;
			for (int i = 0; i < items.length; i++) {
				double before = grams[i];
				for (double candidate : new double[] { before - items[i].stepG(), before + items[i].stepG() }) {
					if (candidate < low[i] - 1e-9 || candidate > high[i] + 1e-9) {
						continue;
					}
					grams[i] = candidate;
					double score = score(grams);
					if (score < best - 1e-12) {
						best = score;
						bestItem = i;
						bestValue = candidate;
					}
					grams[i] = before;
				}
			}
			if (bestItem < 0) {
				return;
			}
			grams[bestItem] = bestValue;
		}
	}

	/** The objective of {@link #descend}, plus a large penalty for breaking an acceptance limit. */
	private double score(double[] grams) {
		Totals t = totals(grams);
		double kcal = t.kcal() / targets.kcal() - 1;
		double proteinGap = t.protein() / Math.max(targets.proteinG(), 1) - 1;
		double fatShort = Math.min(0, (t.fat() - targets.minFatG()) / Math.max(targets.fatG(), 1));
		double score = W_KCAL * kcal * kcal
				+ (proteinGap < 0 ? W_PROTEIN_SHORT : W_PROTEIN_OVER) * proteinGap * proteinGap
				+ W_FAT_SHORT * fatShort * fatShort
				+ W_FAT * square(t.fat() / Math.max(targets.fatG(), 1) - 1)
				+ W_CARBS * square(t.carbs() / Math.max(targets.carbsG(), 1) - 1);
		double[] mealKcal = mealKcal(grams);
		for (int m = 0; m < mealShares.length; m++) {
			score += W_MEAL_SHARE * square(mealKcal[m] / Math.max(mealShares[m] * targets.kcal(), 1) - 1);
		}
		for (int i = 0; i < items.length; i++) {
			if (high[i] > low[i]) {
				score += W_PORTION * square((grams[i] - (low[i] + high[i]) / 2) / (high[i] - low[i]));
			}
		}
		score += 1000 * (square(Math.max(0, lowestKcal() - t.kcal()) / targets.kcal())
				+ square(Math.max(0, t.kcal() - targets.kcal() * (1 + KCAL_TOLERANCE)) / targets.kcal())
				+ square(Math.max(0, MIN_PROTEIN_SHARE * targets.proteinG() - t.protein())
						/ Math.max(targets.proteinG(), 1)));
		return score;
	}

	private Totals totals(double[] grams) {
		double kcal = 0;
		double protein = 0;
		double fat = 0;
		double carbs = 0;
		for (int i = 0; i < items.length; i++) {
			double factor = grams[i] / 100;
			kcal += items[i].kcal() * factor;
			protein += items[i].protein() * factor;
			fat += items[i].fat() * factor;
			carbs += items[i].carbs() * factor;
		}
		return new Totals(kcal, protein, fat, carbs);
	}

	private double[] mealKcal(double[] grams) {
		double[] result = new double[mealShares.length];
		for (int i = 0; i < items.length; i++) {
			result[items[i].meal()] += items[i].kcal() * grams[i] / 100;
		}
		return result;
	}

	private double clamp(double value, int i) {
		return Math.max(low[i], Math.min(high[i], value));
	}

	private static double square(double x) {
		return x * x;
	}
}
