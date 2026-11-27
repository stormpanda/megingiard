# Feature: In-App Help Tutorials

> **Related source:** `companion/ui/src/main/java/com/stormpanda/megingiard/ui/HelpModal.kt`
> _(Per-screen help content composables live inside each screen's own source file.)_

---

## Functional Requirements

### Overview

Secondary-display (Display 4) companion screens in Megingiard (`IntegrationHomeScreen` and `QuickMenu`) display a help icon (?) that opens a nearly-full-height bottom-sheet modal containing scrollable, structured help text describing the screen's purpose and every interactive control visible on that screen. Primary-display (Display 0) controller-navigable menus provide inline card descriptions directly on each settings card. The goal is to give new users enough context to understand the app without leaving it.

### FR-H1: Help Icon Placement

- Secondary-display companion screens with a top-bar or action-bar help trigger MUST display a `HelpIconButton` (`Icons.AutoMirrored.Rounded.HelpOutline`) or equivalent action-row help button.
- The icon MUST be visible and tappable at all times the screen is visible.
- Icons MUST carry the content description `R.string.help_open_cd`.

### FR-H2: Help Modal Appearance

- Tapping the help icon MUST open a bottom-sheet-style modal that covers approximately 93 % of the screen height.
- The modal MUST slide in from the bottom with a concurrent scrim fade-in.
- Tapping the scrim (exposed area above the sheet) MUST dismiss the modal.
- A close button (`Icons.Rounded.Close`, content description `R.string.help_close_cd`) MUST be present in the sheet's title row.
- The sheet MUST have a visual drag handle at the top (non-functional, cosmetic only).
- The content area MUST be scrollable.

### FR-H3: Help Content Structure

- Each modal MUST begin with a `HelpIntro` paragraph describing the screen's overall purpose.
- Related controls MUST be grouped under `HelpSection` headers.
- Each control MUST be documented with a `HelpEntry` row containing the control's icon (if applicable), a short label, and a 1-3 sentence description.
- Descriptions MUST be informative and specific, not generic filler text.

### FR-H4: Localisation

- All help text MUST be defined in `res/values/strings.xml` (English), `res/values-de/strings.xml` (German), `res/values-ru/strings.xml` (Russian), and `res/values-zh-rTW/strings.xml` (Traditional Chinese).
- All `help_*` string keys MUST be present in all locale files.
- No user-visible text may be hardcoded in Kotlin source files.

### FR-H5: Non-Interference

- Opening a help modal MUST NOT affect the screen's underlying state or any running operations (e.g., mirroring, macro playback).
- The modal MUST be fully dismissable via the close button or scrim tap without any side effects.

---

## Technical Implementation

### Shared infrastructure — `HelpModal.kt`

All help UI is built on five shared composables defined in `companion/ui/src/main/java/com/stormpanda/megingiard/ui/HelpModal.kt`:

```
HelpIconButton            — Reusable ? icon button placed in every top bar
HelpModal                 — Bottom-sheet host with scrim, handle, title row, scroll area (uses 8.dp horizontal margin matching QuickMenu and top-left refraction bezel border)
  HelpIntro               — Introductory paragraph at the top of the sheet
  HelpSection             — Category divider with uppercase section title
  HelpEntry               — Single documented UI element (icon + label + description)
```

Sheet geometry:

```
+------------------------------------------+
|  ----  drag handle  ----                 |  <- ~7% scrim exposure above
|  ? Help title                  [Close]   |
|------------------------------------------|
|  INTRO PARAGRAPH                         |
|                                          |  <- verticalScroll Column (~93% height)
|  SECTION A                               |
|  ----------------------------------------|
|  Icon  Label           Description text  |
|  ----------------------------------------|
|  Icon  Label           Description text  |
|  ...                                     |
+------------------------------------------+
```

### Per-screen content composables

`HelpModal` is used for secondary-display companion screens. Each screen contains a `private` composable named `<ScreenName>HelpModal` that calls `HelpModal` and builds its content using the shared helpers. The composable lives immediately after the screen's main composable in the same source file:

| Screen | Content composable | Display |
|---|---|---|
| `IntegrationHomeScreen.kt` | `CompanionHubHelpModal` | Secondary (Display 4) |
| `QuickMenu.kt` | `QuickMenuHelpModal` | Secondary (Display 4) |

### State management

Modal visibility is controlled by a local `Boolean` state variable (`showXxxHelp`) declared with `remember { mutableStateOf(false) }` (or `rememberSaveable` for screens using `Scaffold`). No global state is used; visibility is entirely local to each screen's composable.

### Onboarding Welcome Tour & Wizard

To onboard new users, the app runs a 6-step **Onboarding Welcome Tour Wizard** managed by `OnboardingWizardManager` and hosted inside `OnboardingWizardDialog`:

1. **Multi-Step Onboarding Tour:**
   - **Step 1 (Welcome):** Introduces Megingiard's features and highlights in-app help (`?`) buttons, with an **Exit App** secondary button if the user declines setup.
   - **Step 2 (Edge Gestures):** Explains edge swipe gestures with interactive trial drag pills, static edge labels, checkmark completion animations, a live top/bottom position toggle switch, and an **Auto-Fade Quick Menu Bars** toggle switch.
   - **Step 3 (Theme):** Allows selecting a visual theme for the app with a live preview.
   - **Step 4 (Accessibility Service):** Requires activating the Megingiard Accessibility Service before advancing (`isNextEnabled = isAccessibilityActive`). Offers one-tap activation via the native hardware root bridge (`PServerBinder` when available) or launching Android Accessibility Settings on the primary display (`Display.DEFAULT_DISPLAY`) with a 1s polling loop and live status indicator dot.
   - **Step 5 (Megingiard System Service):** Provides a one-tap automated setup process (via the native hardware root bridge or multi-stage Wireless Debugging) for Developer Options, USB/Wireless Debugging, ADB Wireless Pairing, and System Service Connection with live checklist status icons.
   - **Step 6 (Finished):** Confirms tour completion with a completion icon, summary text, and an explicit **Finish** button.

2. **Tour Versioning & Completion Persistence:**
   - `SettingsManager.welcomeTourCompletedVersion` tracks the integer version of the last completed welcome tour (default `0`, current version `CURRENT_WELCOME_TOUR_VERSION = 1`).
   - The welcome tour automatically launches if `welcomeTourCompletedVersion < CURRENT_WELCOME_TOUR_VERSION`, ensuring that new tour versions are presented even if a user completed an earlier version.
   - **Strict Persistence Rule:** Only explicitly clicking the **Finish** button on the final step (`FinishedStepContent`) persists `setWelcomeTourCompletedVersion(CURRENT_WELCOME_TOUR_VERSION)`.

3. **Footer Navigation & Settings Re-run Option:**
   - Provides **Exit App** (outlined button on Step 1), **Back** (outlined button on Steps 2–6), **Next** (primary button on Steps 1–5), and **Finish** (primary button on Step 6) navigation controls.
   - Users can manually restart the welcome tour anytime via **Global Settings** -> **General** -> **Quick Setup** (or **Reset tutorials** in **Global Settings** -> **General**).

### String resource conventions

All help strings use the prefix `help_` followed by a short feature abbreviation and a descriptor:

```
help_<feature>_title     — Modal title
help_<feature>_intro     — Intro paragraph text
help_<feature>_section_* — Section header label
help_<feature>_*_label   — HelpEntry label
help_<feature>_*_desc    — HelpEntry description
```

Shared strings:

```
help_open_cd   — content description for the ? icon button
help_close_cd  — content description for the Close button
```

### Source Files

| File | Responsibility |
|---|---|
| `ui/HelpModal.kt` | Shared `HelpModal`, `HelpIconButton`, `HelpEntry`, `HelpSection`, `HelpIntro` composables |
| `onboarding/OnboardingWizardManager.kt` | Domain state singleton managing onboarding tour steps and completion state |
| `ui/onboarding/OnboardingWizardDialog.kt` | Multi-step tour host dialog with `OnboardingStepper` header, shared wizard scaffold, and step navigation |
| `ui/WelcomeTutorialDialog.kt` | Step 1 (`WelcomeStepContent`) onboarding content |
| `ui/QuickMenuTutorialDialog.kt` | Step 2 (`QuickMenuStepContent`) gesture trial onboarding content and `QuickMenuGestureTrialOverlay` |
| `ui/QuickMenu.kt` | `QuickMenuHelpModal` content + icon wiring |
| `ui/IntegrationHomeScreen.kt` | `CompanionHubHelpModal` content + icon wiring |
| `res/values/strings.xml` | English help and onboarding strings (prefix `help_` / `welcome_` / `onboarding_`) |
| `res/values-de/strings.xml` | German help and onboarding strings (prefix `help_` / `welcome_` / `onboarding_`) |
| `res/values-ru/strings.xml` | Russian help and onboarding strings (prefix `help_` / `welcome_` / `onboarding_`) |
| `res/values-zh-rTW/strings.xml` | Traditional Chinese help and onboarding strings (prefix `help_` / `welcome_` / `onboarding_`) |
