# OpenSimmer

OpenSimmer controls an Anova sous vide cooker over Bluetooth, with no account and no internet. It
also has a "Turbo" mode, which heats the water above your target and then drops it back, so the
middle of the food gets to temperature sooner. It works without a probe. The planner usually cuts
cook time by about 30 % compared with normal sous vide.

There's an Android app (it doesn't even ask for internet permission) and a Linux desktop app that
talks to the cooker through BlueZ. A command-line tool plans cooks and can fit the bath model to
your own pot from a logged cook.

## Patents, and why this is legal in Canada

OpenSimmer is written and published in Canada. The short answer: the US patents on predictive
sous vide don't apply here, and we found no Canadian patent in the same family. The long answer
follows, including the places where the short answer stops being true.

I'm not a lawyer, and this section isn't legal advice. It's what I found, with sources, so you can
check it yourself.

### The patents in question

Turbo is close to what two Breville/ChefSteps patents describe (Breville makes the Joule cooker):

| Patent | Title | Priority date | Expected expiry | Covers |
|---|---|---|---|---|
| [US11213158B2](https://patents.google.com/patent/US11213158B2/en) | Cooking system | 2018-08-29 | about 2039-02 | A cooker whose processor predicts food temperature for several setpoints and picks the fastest program that keeps the surface-to-core gradient in bounds |
| [US12144454B2](https://patents.google.com/patent/US12144454B2/en) | Cooking device | 2018-08-29 | about 2038-08 | A method that drives the heater, measures water temperature and heater power, estimates the food's temperature, and updates the setpoint so the food reaches target within a gradient limit |

Expiry dates are Google Patents' estimates, not official ones.

### Why they don't bind a Canadian project

1. **Patents are territorial.** A US patent gives its owner rights only inside the United States.
   The US Patent Act says infringement is making, using, selling or importing the invention
   "within the United States" ([35 U.S.C. § 271(a)](https://www.law.cornell.edu/uscode/text/35/271)).
   The Canadian equivalent, section 42 of the
   [Patent Act](https://laws-lois.justice.gc.ca/eng/acts/p-4/section-42.html), gives a patentee
   rights in Canada, and only a patent granted in Canada does that. Writing, publishing and using
   this code in Canada isn't covered by either US patent.
2. **There is no Canadian patent in this family.** Google Patents lists the family's filings: four
   in the US, one international (PCT) application
   ([WO2020047219A1](https://patents.google.com/patent/WO2020047219A1/en)), one in Europe
   ([EP3843591B1](https://patents.google.com/patent/EP3843591B1/en)), four in China and two in
   Australia. None is Canadian.
3. **It's too late to get one.** The only way to bring that PCT application into Canada was a
   national-phase entry, due 30 months after the 2018-08-29 priority date, with limited late
   entry after that. That window closed around 2021–2022. Without a Canadian patent there's
   nothing to infringe in Canada.
4. **The science is older than the patents.** The food model is the one Douglas Baldwin published
   in *Sous Vide Cooking: A Review* (International Journal of Gastronomy and Food Science, 2012),
   six years before the patents' priority date. OpenSimmer's tests reproduce Baldwin's published
   tables. A patent can't take back something already public, though only a court can decide
   whether a given claim is invalid.
5. **Turbo works differently in one key step.** US12144454B2's method measures the heater's power.
   OpenSimmer doesn't: the Anova Mini doesn't report power, so the bath model is learned from
   water temperature alone during preheat and cool-down. Whether that difference avoids a claim
   is a question for a patent lawyer. It changes what the controller measures and how it learns the bath.

To check this yourself: search the
[Canadian Patents Database](https://ised-isde.canada.ca/cipo/patent/) for applicant "ChefSteps" or
"Breville", and look at the family list on either Google Patents page above.

### Where it stops being true

The patents still apply in the countries that granted them. That matters if you're outside Canada:

- United States: Running Turbo in the US may infringe, and the patents run until about
  2038–2039. US law also lets a patent owner sue anyone who "actively induces" infringement in the
  US ([§ 271(b)](https://www.law.cornell.edu/uscode/text/35/271)). In theory that can reach a
  foreign developer who promotes the infringing use to US users. So this project doesn't market
  Turbo to US users, and US users run it at their own risk.
- Europe, China and Australia: Granted family members exist there too (EP3843591B1, CN112804916B
  and others, AU2019330026B2). Same caution as the US.
- Plain sous vide isn't affected anywhere. Holding a bath at a fixed temperature is decades
  old. Only Turbo comes near these patents.
- Commercial licensees: A commercial license from me covers my copyright. It doesn't license
  Breville's patents. If you plan to sell a product that uses Turbo outside Canada, get your own
  freedom-to-operate opinion.

### Copyright and trademarks

- The Bluetooth protocol is public. Anova documents it at developer.anovaculinary.com and
  publishes MIT-licensed reference code. The protocol constants here come from that documentation
  and from Bluetooth captures of my own cooker. None of Anova's app code is in this repository.
- Interoperability is allowed in Canada. Section 30.61 of the
  [Copyright Act](https://laws-lois.justice.gc.ca/eng/acts/c-42/section-30.61.html) lets the owner of a
  program copy make what's needed for interoperability with other software.
- Names: "Anova" appears only to say which cookers this works with. "Joule" is Breville's
  trademark, which is why this project dropped its old working name. OpenSimmer isn't affiliated
  with or endorsed by Anova or Breville.

## Supported cookers

| Model | Status |
|---|---|
| Anova Precision Cooker Mini | Protocol checked on real hardware (firmware 01.00.00). Real cooks so far ran from the Python tools; the apps have not yet driven a real cooker |
| Anova Precision Cooker Nano | Not yet ([how to add it](docs/adding-a-device.md)) |
| Original Anova A2/A3 | Not yet |

## Install

See [release/README.md](release/README.md) for downloads and setup.

To build it yourself you need JDK 17 or newer:

```bash
./gradlew :core:test :cli:installDist      # model and planner tests, then the CLI
./gradlew :desktop:run                     # Linux desktop app
cli/build/install/cli/bin/cli plan --thickness 30 --weight 400 --target 55
```

The Android app builds only when `ANDROID_HOME` is set. GitHub Actions builds the APK on every push
and uploads it as the `openjoule-debug-apk` artifact.

Both apps include a demo cooker: a simulated Mini with a bath and a steak, running at 30×
speed. You can try a whole Turbo cook with no hardware.

## How Turbo works without a probe

The full write-up is in [docs/thermal-model.md](docs/thermal-model.md). The short version:

1. The food is modelled with the heat equation from Baldwin, *Sous Vide Cooking: A Review* (2012).
   The tests check the model against Baldwin's published heating and pasteurization tables.
2. The bath model learns your pot from the cooker's own temperature readings during preheat and
   cool-down, so it needs no power meter.
3. The planner picks the high setpoint and the time to drop back. It runs three versions of the
   food at once: a typical one for doneness, a slow one for pasteurization, and a fast one so the
   middle never ends up more than 1.5 °C over target.
4. During the cook it re-plans every minute from the measured water temperature.

If the meat heats slower than the model expects, the bath is already back at your target by then,
and the cook carries on as ordinary sous vide. Planning around fast meat is why Turbo saves about
30 % rather than the 50 % in the Breville patent.

(The code and some docs still use the old working name `openjoule`. Renaming the packages comes
later.)

## Layout

```
core/      Kotlin/JVM: thermal model, planner, cook session, Bluetooth drivers, tests
shared/    UI and app logic shared by the Android and desktop apps
app/       Android app (built in CI)
desktop/   Linux desktop app (Compose Desktop + BlueZ)
cli/       command line
tools/     Python tools for hardware checks, plus logs from real cooks
docs/      protocol notes, thermal model, adding a device
```

Contributors should start with [docs/HANDOFF.md](docs/HANDOFF.md).

## Food safety

This is experimental software. The pasteurization maths follows published tables, but it has been
tested on one cooker in one pot. Check your food with a thermometer until you trust your setup.
You are responsible for what you eat.

## License

OpenSimmer is released under the [PolyForm Noncommercial License 1.0.0](LICENSE).

- Free for personal use, hobby projects, research, education, charities and other
  noncommercial work. You can read, change and share the code.
- Commercial use needs a paid license. That covers selling it, putting it in a paid product
  or service, or using it inside a business. Open an issue titled "Commercial license" to get in
  touch.

This is a source-available license. It is not an OSI "open source" license, because those can't
forbid commercial use.

Patents and trademarks are covered [at the top](#patents-and-why-this-is-legal-in-canada).
