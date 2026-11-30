# W8: Joule Reference Data — Execution Plan

**Goal:** extract Anova's cooking guide data (time, temperature, thickness, doneness per food type)
to fit OpenJoule's **nominal** food model parameters (α, h, shape). Safety models (slow/fast) stay
tied to the literature — a reference-data error can never make a plan less safe.

**Status of W8 Step 1 (answered):** the Joule app (v3.6.7, React Native + Hermes) stores its
cooking guides in **Firebase Firestore**, not computed on-device. There is no local thermal solver
in the JS bundle. The app fetches guide "variations" (time/temp/doneness combos per food slug) from
Firestore on demand.

---

## What the app knows

From the Hermes bundle strings, the data model is:

- **Food slugs** (category/item): `beef/ribeye-steak`, `beef/tenderloin-steak`, `beef/strip-steak`,
  `beef/hamburger`, `beef/brisket`, `pork/pork-chop`, `pork/pork-tenderloin`,
  `pork/pork-shoulder`, `pork/pork-ribs`, `pork/breakfast-ham-canadian-bacon`,
  `pork/pork-sausage`, `poultry/chicken-breast`, `poultry/chicken-thigh`,
  `poultry/turkey-breast`, `lamb/rack-of-lamb`, `lamb/leg-of-lamb`,
  `eggs/poached-egg`, `eggs/softboiled-egg`, `eggs/hardboiled-egg`,
  `seafood/salmon`, `seafood/halibut`, `seafood/lobster`, `seafood/shrimp`, `seafood/tuna`,
  `vegetables/carrots`, and more.
- **Per variation:** `doneness`, `thickness`, `temperature`, `time` (the guide's recommended
  cook time and temperature for that combination).
- **UI fields:** `GuideTimeAndTemperatureValue`, `guideVariationTitle`, `variationIndex`.
- **Image CDN:** `anova-recipe-images.s3.amazonaws.com`.

The app function `getGuideForVariationID` fetches a single guide from Firestore.

---

## Approaches (owner's decision)

### Option A: Manual transcription from the Anova app (recommended)

**How:** open the Anova app on the phone, navigate each food → each doneness → each thickness, and
record the time and temperature it shows. ~25 foods × ~4 doneness levels × ~4 thicknesses ≈ 400
data points. A spreadsheet takes a few hours.

**Pros:**
- Zero legal risk — you're reading the UI of an app you own.
- No server contact from our tooling.
- The data is small enough to type.

**Cons:**
- Tedious.
- May miss hidden variations.

### Option B: Intercept the Firestore traffic with the phone

**How:** run the Anova app through a proxy (mitmproxy on the laptop), read the Firestore responses
as they come in. Navigate through the guides; the proxy captures the JSON.

**Pros:**
- Gets the exact data model and all fields (thickness ranges, internal notes).
- One pass through the UI captures everything.

**Cons:**
- Requires certificate pinning bypass or trusting a custom CA on the phone.
- May violate Anova's ToS (intercepting their API traffic).
- More setup.

### Option C: Query Firestore directly

**How:** extract the Firebase project config from the APK resources, use the Firestore REST API to
read the guides collection.

**Pros:**
- Complete data in one shot.
- Scriptable.

**Cons:**
- Almost certainly requires authentication (Firebase Auth with an Anova account).
- **Highest legal risk** — programmatic access to their database.
- If they rate-limit or log, it's visible.

---

## Recommended path: Option A, then fit

### Phase 1: Collect (owner, on the phone)

1. Open the Anova app on the phone (the owner's own account).
2. For each food type, record into a CSV:

   ```
   slug,doneness,thickness_mm,temp_c,time_min
   beef/ribeye-steak,rare,25,51.5,60
   beef/ribeye-steak,rare,38,51.5,120
   beef/ribeye-steak,medium-rare,25,54.5,60
   ...
   ```

3. Priority foods (we have real cook data or will cook soon):
   - `beef/ribeye-steak` — cook 5
   - `beef/tenderloin-steak` — cook 4
   - `beef/strip-steak`
   - `poultry/chicken-breast` — cook 3 comparison
   - `poultry/turkey-breast` — cook 3 comparison
   - `pork/pork-chop`
   - `eggs/poached-egg`, `eggs/softboiled-egg`

4. Note the app version (3.6.7) and date. If a food offers a thickness slider, record the
   endpoints and a few interior points.

### Phase 2: Fit (us, in core)

**Script:** `cli fit-food` or a test-harness script.

**What we're fitting:** for each food slug, find the `(α, h, beta)` triple whose `FoodSolver`
prediction best matches the Joule's time-at-temperature data.

```
for each food:
    for candidate (α, h, β) in grid:
        for each (thickness, temp, time) data point:
            run FoodSolver(halfThickness, β, α, h, k=α*ρ*cp)
            simulate until core reaches (temp - X) where X accounts for Joule's
              likely definition of "done" (core at target, or some offset)
            error += (predicted_time - joule_time)²
    best = argmin(error)
    store as Foods.NOMINAL[slug] = FoodModel(α=best.α, h=best.h, β=best.β, ...)
```

**Constraints on the fit:**
- α must stay within the literature range for that food class (Baldwin Table 1, Rask 1989).
- h must stay within 100–500 W/m²·K (the sous vide convection range).
- β must be 0 (slab) for steaks/chops, 2 (sphere) for eggs, etc. — or fit it.
- **Slow and fast models are NOT fitted.** They stay at literature min/max.

**Hold-out:** 20% of data points, randomly selected per food. Acceptance:
- Hold-out median error ≤ 5%.
- No food's hold-out error > 10%.
- Baldwin Tables 1 and 2 reproduction unchanged.
- `SafetySweepTest` green.

### Phase 3: Validate against our cooks

Compare the fitted nominal model's predictions to our real cook outcomes:
- Cook 1 (sirloin, 142g, 30mm) — did the fitted α predict a done time close to what we saw?
- Cook 3 (turkey patties) — does the poultry α match?
- Cook 4 (filet), Cook 5 (ribeye) — same check.

Disagreements are interesting: they tell us either the Joule's data is calibrated differently
(probe data vs. physics) or our bath model is off.

### Phase 4: Ship as `Foods` entries

- Add a `NOMINAL_FITTED` map in `Foods.kt` alongside the literature-based entries.
- The planner uses `NOMINAL_FITTED[slug]` when the user picks a food type, falling back to the
  literature nominal when no fit exists.
- Attribute: "nominal parameters fitted to published Anova Joule guide data, v3.6.7, [date]."
  No Anova code or data files in the repo — only the fitted constants.

---

## What we skip

- **Server-side scraping** (Option C). Too much legal exposure for too little gain over manual.
- **Proxy interception** (Option B). Same risk, unnecessary for ~400 data points.
- **Fitting slow/fast models.** Those stay on the literature. A reference error must not weaken
  safety.
- **Recipes, images, instructions.** We want only time/temp/thickness/doneness — the physics.
- **Automatic updates.** This is a one-time fit. If the Joule app changes its data, we re-collect
  manually.

## Risks

- **The Joule's times may include a hidden safety margin or rounding** that our fit absorbs as a
  biased α. Validation against real cooks (Phase 3) catches this.
- **"Done" definition mismatch.** The Joule may define done as "core at target" or "core within
  X °C of target" or "pasteurized." If our fit assumes the wrong definition, α will be off. Try
  fitting both definitions and pick the one with lower error.
- **Thickness definition.** The Joule may measure total thickness (our halfThickness × 2) or
  something else. Check the app's UI text for each food.
- **Missing data.** Some foods may have few variations (eggs: temperature only, no thickness).
  Those give a temperature fit but not an α fit.

## Decision needed

**Owner:** which approach (A, B, or C) are you comfortable with? Recommendation is A (manual
transcription), which has zero legal risk and gets us everything we need for the fit.
