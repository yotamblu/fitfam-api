-- Menu suggestions ("nutrition"): a curated food catalog and each customer's own data.
-- Structure only: catalog rows are imported by a local command, never by a migration.
-- All nutrient values are per 100 g. Every table holding customer data is deleted with the user.

create extension if not exists pg_trgm;

create table foods (
    id              bigint generated always as identity primary key,
    -- the food's code in the national nutrition database it came from
    source_code     bigint unique,
    name_he         text not null unique,
    category        text not null,
    -- what it contributes to a meal: P protein, C carbohydrate, V vegetable, R fruit, F fat, N seasoning / other
    role            text not null,
    kosher_type     text not null,
    vegetarian      boolean not null,
    vegan           boolean not null,
    -- basics (salt, oil, water, spices) are assumed in the pantry until the customer unchecks them
    is_basic        boolean not null default false,
    -- whether the weight is of the raw food, the cooked food, or the food as sold
    state           text not null,
    kcal            numeric(7, 2) not null,
    protein         numeric(6, 2) not null,
    fat             numeric(6, 2) not null,
    carbs           numeric(6, 2) not null,
    allergens       text[] not null default '{}',
    may_contain     text[] not null default '{}',
    -- a food whose allergen flags were not checked is never offered to a customer with allergies
    reviewed        boolean not null default false,
    reviewed_by     text,
    default_measure text,
    min_g           numeric(6, 1) not null,
    max_g           numeric(6, 1) not null,
    step_g          numeric(6, 1) not null,
    active          boolean not null default true,
    updated_at      timestamptz not null default now(),
    constraint foods_category_valid check (category in ('PROTEIN', 'CARB', 'PRODUCE', 'FAT', 'DAIRY', 'PANTRY')),
    constraint foods_role_valid check (role in ('P', 'C', 'V', 'R', 'F', 'N')),
    constraint foods_kosher_valid check (kosher_type in ('meat', 'dairy', 'parve', 'fish')),
    constraint foods_state_valid check (state in ('raw', 'cooked', 'asis')),
    constraint foods_nutrients_valid check (kcal >= 0 and protein >= 0 and fat >= 0 and carbs >= 0),
    constraint foods_portion_valid check (min_g >= 0 and max_g >= min_g and step_g > 0)
);
create index foods_name_trgm_idx on foods using gin (name_he gin_trgm_ops);

create table food_aliases (
    food_id bigint not null references foods (id) on delete cascade,
    alias   text not null,
    primary key (food_id, alias)
);
create index food_aliases_trgm_idx on food_aliases using gin (alias gin_trgm_ops);

create table food_measures (
    food_id bigint not null references foods (id) on delete cascade,
    name_he text not null,
    grams   numeric(7, 1) not null,
    primary key (food_id, name_he),
    constraint food_measures_grams_valid check (grams > 0)
);

-- Body data is health information: it exists only after the separate 'nutrition' consent.
create table nutrition_profiles (
    user_id          uuid primary key references users (id) on delete cascade,
    sex              text not null,
    age              integer not null,
    height_cm        integer not null,
    weight_kg        numeric(5, 1) not null,
    activity         text not null,
    diet             text not null default 'any',
    kosher           boolean not null default false,
    allergens        text[] not null default '{}',
    excluded_basics  bigint[] not null default '{}',
    goal             text,
    meals_per_day    integer,
    -- when the customer confirmed that none of the excluding conditions applies; which one is never stored
    declared_at      timestamptz not null,
    updated_at       timestamptz not null default now(),
    constraint nutrition_profiles_sex_valid check (sex in ('male', 'female')),
    constraint nutrition_profiles_age_valid check (age between 13 and 100),
    constraint nutrition_profiles_height_valid check (height_cm between 130 and 230),
    constraint nutrition_profiles_weight_valid check (weight_kg between 35 and 250),
    constraint nutrition_profiles_activity_valid check (activity in ('mostly_sitting', 'on_feet', 'physical')),
    constraint nutrition_profiles_diet_valid check (diet in ('any', 'vegetarian', 'vegan')),
    constraint nutrition_profiles_goal_valid check (goal is null or goal in ('mass', 'cut', 'maintain')),
    constraint nutrition_profiles_meals_valid check (meals_per_day is null or meals_per_day between 3 and 5)
);

create table pantry_items (
    user_id  uuid not null references users (id) on delete cascade,
    food_id  bigint not null references foods (id) on delete cascade,
    added_at timestamptz not null default now(),
    primary key (user_id, food_id)
);

create table food_dislikes (
    user_id    uuid not null references users (id) on delete cascade,
    food_id    bigint not null references foods (id) on delete cascade,
    created_at timestamptz not null default now(),
    primary key (user_id, food_id)
);

-- A saved menu keeps the values it was generated with, so later catalog changes do not rewrite it.
create table meal_plans (
    id         uuid primary key default gen_random_uuid(),
    user_id    uuid not null references users (id) on delete cascade,
    goal       text not null,
    target     jsonb not null,
    totals     jsonb not null,
    -- false for a closest menu that does not reach the target and is labelled as such
    on_target  boolean not null,
    favorite   boolean not null default false,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);
create index meal_plans_user_idx on meal_plans (user_id, created_at desc);

create table meals (
    id       uuid primary key default gen_random_uuid(),
    plan_id  uuid not null references meal_plans (id) on delete cascade,
    user_id  uuid not null references users (id) on delete cascade,
    position integer not null,
    title_he text not null,
    steps    jsonb not null default '[]'::jsonb,
    constraint meals_position unique (plan_id, position)
);

create table meal_items (
    id       uuid primary key default gen_random_uuid(),
    meal_id  uuid not null references meals (id) on delete cascade,
    user_id  uuid not null references users (id) on delete cascade,
    position integer not null,
    food_id  bigint references foods (id) on delete set null,
    name_he  text not null,
    role     text not null,
    state    text not null,
    grams    numeric(6, 1) not null,
    measure  text,
    kcal     numeric(7, 1) not null,
    protein  numeric(6, 1) not null,
    fat      numeric(6, 1) not null,
    carbs    numeric(6, 1) not null,
    constraint meal_items_position unique (meal_id, position)
);

create table food_requests (
    id         uuid primary key default gen_random_uuid(),
    user_id    uuid not null references users (id) on delete cascade,
    name       text not null,
    created_at timestamptz not null default now(),
    constraint food_requests_name_valid check (char_length(name) between 1 and 80)
);

-- one row per menu generation, for the daily limit (deleting a menu does not give the attempt back)
create table nutrition_generations (
    id         uuid primary key default gen_random_uuid(),
    user_id    uuid not null references users (id) on delete cascade,
    created_at timestamptz not null default now()
);
create index nutrition_generations_user_idx on nutrition_generations (user_id, created_at desc);

alter table user_consents drop constraint user_consents_kind_valid;
alter table user_consents add constraint user_consents_kind_valid
    check (kind in ('terms', 'health_declaration', 'ai_chat', 'nutrition'));

alter table foods enable row level security;
alter table food_aliases enable row level security;
alter table food_measures enable row level security;
alter table nutrition_profiles enable row level security;
alter table pantry_items enable row level security;
alter table food_dislikes enable row level security;
alter table meal_plans enable row level security;
alter table meals enable row level security;
alter table meal_items enable row level security;
alter table food_requests enable row level security;
alter table nutrition_generations enable row level security;
