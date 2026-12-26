package com.fitfam.api.nutrition;

/**
 * Every number behind the menu suggestions, in one place so it can be reviewed and changed together. These are general
 * starting values for estimates, not dietary advice.
 */
public final class NutritionRules {

	public static final int MIN_AGE = 18;
	public static final int MAX_AGE = 90;
	public static final int MIN_HEIGHT_CM = 130;
	public static final int MAX_HEIGHT_CM = 230;
	public static final double MIN_WEIGHT_KG = 35;
	public static final double MAX_WEIGHT_KG = 250;
	public static final int MAX_SESSIONS_PER_WEEK = 14;

	/** Activity factors for daily life WITHOUT training; training is added separately, so it is not counted twice. */
	public static final double ACTIVITY_MOSTLY_SITTING = 1.30;
	public static final double ACTIVITY_ON_FEET = 1.45;
	public static final double ACTIVITY_PHYSICAL = 1.60;

	/** Effort of a training session in METs; one MET (rest) is already part of the daily factor. */
	public static final double TRAINING_MET = 7.0;
	public static final int DEFAULT_SESSIONS_PER_WEEK = 3;
	public static final int DEFAULT_SESSION_MINUTES = 50;

	/** cut: share below maintenance (allowed band 0.15 to 0.20) */
	public static final double CUT_DEFICIT = 0.175;
	/** mass: share above maintenance (allowed band 0.05 to 0.15) */
	public static final double MASS_SURPLUS = 0.10;
	/** fastest planned weight loss, share of body weight per week */
	public static final double MAX_WEEKLY_LOSS = 0.01;
	public static final double KCAL_PER_KG_BODY_WEIGHT = 7700;
	/** below this body mass index a cut is not offered */
	public static final double UNDERWEIGHT_BMI = 18.5;

	public static final int FLOOR_KCAL_MALE = 1500;
	public static final int FLOOR_KCAL_FEMALE = 1200;

	/** protein, grams per kg of reference weight */
	public static final double PROTEIN_MASS = 1.8;
	public static final double PROTEIN_CUT = 2.0;
	public static final double PROTEIN_MAINTAIN = 1.6;

	/** from this body mass index, protein is based on an adjusted weight instead of the real one */
	public static final double HIGH_BMI = 30;
	public static final double ADJUSTED_WEIGHT_REFERENCE_BMI = 25;
	public static final double ADJUSTED_WEIGHT_SHARE = 0.25;

	public static final double MIN_FAT_PER_KG = 0.7;
	/** usual share of energy from fat; lowered towards the minimum when carbohydrate would be short */
	public static final double FAT_ENERGY_SHARE = 0.27;
	public static final double PREFERRED_MIN_CARBS_PER_KG = 3.0;

	/** a menu is accepted when energy is within this share of the target ... */
	public static final double KCAL_TOLERANCE = 0.05;
	/** ... protein reaches this share of the target ... */
	public static final double MIN_PROTEIN_SHARE = 0.95;
	/** ... and fat reaches this share of the minimum */
	public static final double MIN_FAT_SHARE = 0.95;

	/** what the pantry needs before a menu can be generated */
	public static final int NEEDED_PROTEIN = 2;
	public static final int NEEDED_CARB = 1;
	public static final int NEEDED_PRODUCE = 1;
	public static final int NEEDED_FAT = 1;
	public static final int SUGGESTIONS = 5;

	/** share of the day's energy per meal */
	public static double[] mealShares(int meals) {
		return switch (meals) {
			case 3 -> new double[] { 0.30, 0.40, 0.30 };
			case 4 -> new double[] { 0.25, 0.35, 0.15, 0.25 };
			case 5 -> new double[] { 0.22, 0.10, 0.33, 0.12, 0.23 };
			default -> throw new IllegalArgumentException("meals per day must be 3 to 5");
		};
	}

	private NutritionRules() {
	}
}
