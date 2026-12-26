package com.fitfam.api.nutrition;

import static com.fitfam.api.nutrition.NutritionRules.*;

import java.util.Optional;

/** Daily energy and macronutrient estimates. Pure: no database, no AI. */
public final class TargetCalculator {

	public enum Sex {
		MALE, FEMALE
	}

	public enum Activity {
		MOSTLY_SITTING(ACTIVITY_MOSTLY_SITTING), ON_FEET(ACTIVITY_ON_FEET), PHYSICAL(ACTIVITY_PHYSICAL);

		private final double factor;

		Activity(double factor) {
			this.factor = factor;
		}
	}

	public enum Goal {
		MASS(PROTEIN_MASS), CUT(PROTEIN_CUT), MAINTAIN(PROTEIN_MAINTAIN);

		private final double proteinPerKg;

		Goal(double proteinPerKg) {
			this.proteinPerKg = proteinPerKg;
		}
	}

	public record Person(Sex sex, int age, int heightCm, double weightKg, Activity activity, int sessionsPerWeek,
			int sessionMinutes) {
	}

	/**
	 * @param goal the goal actually applied (a cut becomes maintenance for an underweight person)
	 * @param floorKcal no menu may go below this
	 * @param floorApplied the floor raised the energy target
	 */
	public record Targets(Goal goal, int restingKcal, int maintenanceKcal, int kcal, int floorKcal,
			boolean floorApplied, int proteinG, int fatG, int minFatG, int carbsG) {
	}

	private TargetCalculator() {
	}

	/** Empty for anyone under the minimum age: they get no energy targets at all. */
	public static Optional<Targets> calculate(Person person, Goal requested) {
		if (person.age() < MIN_AGE) {
			return Optional.empty();
		}
		check(person);
		double weight = person.weightKg();
		double heightM = person.heightCm() / 100.0;
		double bmi = weight / (heightM * heightM);

		// Mifflin-St Jeor
		double resting = 10 * weight + 6.25 * person.heightCm() - 5 * person.age()
				+ (person.sex() == Sex.MALE ? 5 : -161);
		double trainingPerDay = (TRAINING_MET - 1) * weight * (person.sessionMinutes() / 60.0)
				* person.sessionsPerWeek() / 7.0;
		double maintenance = resting * person.activity().factor + trainingPerDay;

		Goal goal = requested == Goal.CUT && bmi < UNDERWEIGHT_BMI ? Goal.MAINTAIN : requested;
		double energy = switch (goal) {
			case CUT -> maintenance - Math.min(maintenance * CUT_DEFICIT,
					weight * MAX_WEEKLY_LOSS * KCAL_PER_KG_BODY_WEIGHT / 7);
			case MASS -> maintenance * (1 + MASS_SURPLUS);
			case MAINTAIN -> maintenance;
		};

		int floor = (int) Math.ceil(Math.max(resting,
				person.sex() == Sex.MALE ? FLOOR_KCAL_MALE : FLOOR_KCAL_FEMALE));
		int kcal = (int) Math.round(energy);
		boolean floorApplied = kcal < floor;
		kcal = Math.max(kcal, floor);

		double reference = weight;
		if (bmi >= HIGH_BMI) {
			double base = ADJUSTED_WEIGHT_REFERENCE_BMI * heightM * heightM;
			reference = base + ADJUSTED_WEIGHT_SHARE * (weight - base);
		}
		int protein = (int) Math.round(reference * goal.proteinPerKg);
		int minFat = (int) Math.ceil(weight * MIN_FAT_PER_KG);
		int fat = Math.max(minFat, (int) Math.round(kcal * FAT_ENERGY_SHARE / 9));

		double wantedCarbs = PREFERRED_MIN_CARBS_PER_KG * reference;
		double carbs = (kcal - 4.0 * protein - 9.0 * fat) / 4;
		if (carbs < wantedCarbs && fat > minFat) {
			fat = Math.max(minFat, (int) Math.floor((kcal - 4.0 * protein - 4.0 * wantedCarbs) / 9));
			carbs = (kcal - 4.0 * protein - 9.0 * fat) / 4;
		}

		return Optional.of(new Targets(goal, (int) Math.round(resting), (int) Math.round(maintenance), kcal, floor,
				floorApplied, protein, fat, minFat, (int) Math.max(0, Math.round(carbs))));
	}

	private static void check(Person p) {
		if (p.sex() == null || p.activity() == null || p.age() > MAX_AGE || p.heightCm() < MIN_HEIGHT_CM
				|| p.heightCm() > MAX_HEIGHT_CM || !(p.weightKg() >= MIN_WEIGHT_KG && p.weightKg() <= MAX_WEIGHT_KG)
				|| p.sessionsPerWeek() < 0 || p.sessionsPerWeek() > MAX_SESSIONS_PER_WEEK || p.sessionMinutes() < 0
				|| p.sessionMinutes() > 300) {
			throw new IllegalArgumentException("person out of range");
		}
	}
}
