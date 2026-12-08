# Feature: Localization

> **Related source:** `companion/ui/src/main/res/values*/strings.xml`,
> `gamefocus/ui/src/main/res/values*/strings.xml`,
> `shared/ui/src/main/res/values*/strings.xml`

---

## Functional Requirements

### Overview

Megingiard ships user-facing text in English (default), German, Russian, and Traditional Chinese.
Users can follow the system locale or force a language from Global Settings → General.
Privileged Auto Setup must understand the system language too, because it navigates Android Settings
by matching localized labels.

### FR-L1: Supported UI Locales

- The app MUST provide a complete `strings.xml` for every advertised locale:
  `values` (English), `values-de`, `values-ru`, and `values-zh-rTW`.
- German, Russian, and Traditional Chinese resources MUST contain every translatable resource name
  from the default `values/strings.xml`; stale names are forbidden.
- Resource parity is build-enforced by `verifyArchitectureRules`; a missing or stale translation
  fails the build.

### FR-L2: Language Selection

- Global Settings → General MUST offer System default, English, Deutsch, Русский, and 繁體中文.
- Selecting a language MUST persist the choice and apply it to the app, overlays, and
  `Presentation` windows without restarting the process.
- System default MUST follow the device locale, including Russian.

### FR-L3: Privileged Auto Setup Language Support

- Every UI locale MUST also be supported by `AutoSetupLanguageConfig` (see `CONTRIBUTING.md`).
- Russian Auto Setup keywords MUST use the AOSP Russian Settings labels for Build number,
  Wireless debugging, USB debugging, the pairing-code row, developer options, and the allow/OK
  confirmation.
- Unsupported system languages MUST still surface the onboarding warning instead of guessing.

### FR-L4: Store and System Integration

- The Companion manifest MUST advertise the supported locales through `android:localeConfig`
  (`res/xml/locales_config.xml`) so Android 13+ per-app language settings expose them.
- Locale names in the picker are autonyms (English, Deutsch, Русский, 繁體中文).

---

## Technical Implementation

### Resource Layout

| Location | Purpose |
| --- | --- |
| `companion/ui/src/main/res/values*/strings.xml` | Companion UI, overlays, help, onboarding |
| `gamefocus/ui/src/main/res/values*/strings.xml` | Game Focus launcher UI (unreleased, kept in parity) |
| `shared/ui/src/main/res/values*/strings.xml` | Shared design-system and dialog strings |
| `companion/ui/src/debug/res/values*/strings.xml` | Debug-only app name |
| `gamefocus/ui/src/debug/res/values*/strings.xml` | Debug-only launcher name |

### Runtime Language Switching

```
SettingsManager.appLanguage (StateFlow)
        │
        ├── MainActivity → LocaleManager.applicationLocales
        └── PrimaryOverlayManager → createConfigurationContext(locale)
```

`AppLanguage` is persisted by enum name in DataStore. `MainActivity` applies it through the
framework `LocaleManager`; overlay and `Presentation` composition use a configuration context so
service-owned windows pick up the same locale.

### Translation Parity Check

`build-logic` compares each `values-<lang>/strings.xml` against `values/strings.xml`:

- missing translatable name → `MISSING_TRANSLATION`
- locale name absent from the default file → `STALE_TRANSLATION`

There are no plurals in the current resource sets; count strings use explicit count labels
(for example `Шагов: %1$d`) to avoid Russian case agreement issues.

### Auto Setup Keywords

`AutoSetupLanguageConfig` maps the system locale to the exact labels Android Settings renders.
Russian labels were taken from AOSP `SettingsLib` and `Settings` Russian resources
(Android 13/14): `Номер сборки`, `Отладка по Wi-Fi`, `Отладка по USB`,
`Подключить устройство с помощью кода подключения`, `Для разработчиков`, `Разрешить`.

### Adding a Locale

1. Copy `values/strings.xml` into `values-<tag>/strings.xml` and translate every entry.
2. Add `values-<tag>` to companion, gamefocus, and shared UI where the module has user text.
3. Add the locale to `res/xml/locales_config.xml`.
4. Extend `AppLanguage`, its display-name mapping, and both locale-resolution `when` blocks.
5. Add the matching `AutoSetupLanguageConfig` plus unit tests, then run the Auto Setup
   permutations from `CONTRIBUTING.md` on a dual-screen device.
6. Update the locale lists in `AGENTS.md`, `docs/agents/CODING_GUIDE.md`, and this file.
7. Check navigation labels on a dual-screen device. The Settings sidebar, Quick Menu buttons, Hub
   tool tiles, and MacroPad editor sidebar truncate long labels; shorten them in the locale instead
   of relying on ellipsis.

### Source Files

| File | Responsibility |
| --- | --- |
| `companion/ui/src/main/res/values/strings.xml` | English source strings |
| `companion/ui/src/main/res/values-de/strings.xml` | German translations |
| `companion/ui/src/main/res/values-ru/strings.xml` | Russian translations |
| `companion/ui/src/main/res/values-zh-rTW/strings.xml` | Traditional Chinese translations |
| `companion/ui/src/main/res/xml/locales_config.xml` | Android per-app locale list |
| `companion/domain/.../settings/SettingsManager.kt` | `AppLanguage` enum and persistence |
| `companion/ui/.../settings/GlobalSettingsComponents.kt` | Language display names |
| `companion/ui/.../MainActivity.kt` | Applies `LocaleManager.applicationLocales` |
| `companion/ui/.../ui/PrimaryOverlayManager.kt` | Locale for overlays and presentations |
| `shared/core/.../privd/AutoSetupLanguageConfig.kt` | Localized Android Settings keywords |
| `build-logic/.../VerifyArchitectureRulesTask.kt` | Build-enforced translation parity |
