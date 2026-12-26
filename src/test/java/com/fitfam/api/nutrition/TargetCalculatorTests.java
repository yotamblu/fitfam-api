package com.fitfam.api.nutrition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.fitfam.api.nutrition.TargetCalculator.Activity;
import com.fitfam.api.nutrition.TargetCalculator.Goal;
import com.fitfam.api.nutrition.TargetCalculator.Person;
import com.fitfam.api.nutrition.TargetCalculator.Sex;
import com.fitfam.api.nutrition.TargetCalculator.Targets;

class TargetCalculatorTests {

	private static final Person MAN = new Person(Sex.MALE, 30, 180, 80, Activity.MOSTLY_SITTING, 3, 50);

	private static Targets of(Person person, Goal goal) {
		return TargetCalculator.calculate(person, goal).orElseThrow();
	}

	@Test
	void mifflinStJeorPlusDailyLifeAndTraining() {
		Targets t = of(MAN, Goal.MAINTAIN);
		assertThat(t.restingKcal()).isEqualTo(1780);
		// 1780 * 1.30 + 6 METs * 80 kg * 50/60 h * 3 / 7
		assertThat(t.maintenanceKcal()).isEqualTo(2485);
		assertThat(t.kcal()).isEqualTo(2485);
		assertThat(t.proteinG()).isEqualTo(128);
		assertThat(4 * t.proteinG() + 9 * t.fatG() + 4 * t.carbsG()).isBetween(t.kcal() - 5, t.kcal() + 5);
		assertThat(t.fatG()).isGreaterThanOrEqualTo(56);
	}

	@Test
	void cutAndMassStayInsideTheirBands() {
		int maintenance = of(MAN, Goal.MAINTAIN).kcal();
		assertThat((double) of(MAN, Goal.CUT).kcal() / maintenance).isBetween(0.80, 0.85);
		assertThat((double) of(MAN, Goal.MASS).kcal() / maintenance).isBetween(1.05, 1.15);
		assertThat(of(MAN, Goal.CUT).proteinG()).isEqualTo(160);
		assertThat(of(MAN, Goal.MASS).proteinG()).isEqualTo(144);
	}

	@Test
	void underEighteenGetsNoTargets() {
		Person minor = new Person(Sex.FEMALE, 17, 165, 60, Activity.ON_FEET, 3, 50);
		for (Goal goal : Goal.values()) {
			assertThat(TargetCalculator.calculate(minor, goal)).isEmpty();
		}
	}

	@Test
	void neverBelowRestingEnergyOrTheFixedFloor() {
		for (Sex sex : Sex.values()) {
			for (int age : new int[] { 18, 45, 90 }) {
				for (int height : new int[] { 130, 165, 210 }) {
					for (double weight : new double[] { 35, 60, 120, 250 }) {
						for (Goal goal : Goal.values()) {
							Targets t = of(new Person(sex, age, height, weight, Activity.MOSTLY_SITTING, 0, 0), goal);
							assertThat(t.kcal()).isGreaterThanOrEqualTo(t.restingKcal())
									.isGreaterThanOrEqualTo(sex == Sex.MALE ? 1500 : 1200);
							assertThat(t.fatG()).isGreaterThanOrEqualTo(t.minFatG());
						}
					}
				}
			}
		}
	}

	@Test
	void theFloorRaisesASmallPersonsCut() {
		Targets t = of(new Person(Sex.FEMALE, 60, 150, 50, Activity.MOSTLY_SITTING, 0, 0), Goal.CUT);
		assertThat(t.floorApplied()).isTrue();
		assertThat(t.kcal()).isEqualTo(1200);
	}

	@Test
	void underweightIsNotPutOnACut() {
		Targets t = of(new Person(Sex.FEMALE, 25, 175, 52, Activity.ON_FEET, 3, 50), Goal.CUT);
		assertThat(t.goal()).isEqualTo(Goal.MAINTAIN);
		assertThat(t.kcal()).isEqualTo(t.maintenanceKcal());
	}

	@Test
	void highBodyMassUsesAnAdjustedWeightForProtein() {
		Targets t = of(new Person(Sex.MALE, 40, 175, 130, Activity.ON_FEET, 3, 50), Goal.CUT);
		assertThat(t.proteinG()).isEqualTo(180); // 76.6 + 0.25 * 53.4 = 89.9 kg, times 2.0
		// the planned loss never passes 1 % of body weight a week
		assertThat(t.maintenanceKcal() - t.kcal()).isLessThanOrEqualTo(1430);
	}

	@Test
	void rejectsImpossibleInput() {
		assertThatThrownBy(() -> of(new Person(Sex.MALE, 30, 180, Double.NaN, Activity.ON_FEET, 3, 50), Goal.CUT))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> of(new Person(Sex.MALE, 30, 90, 80, Activity.ON_FEET, 3, 50), Goal.CUT))
				.isInstanceOf(IllegalArgumentException.class);
	}
}
