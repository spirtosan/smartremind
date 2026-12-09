# SmartRemind

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](https://www.gnu.org/licenses/gpl-3.0)
[![Buy Me a Coffee](https://img.shields.io/badge/Buy%20Me%20a%20Coffee-support-yellow.svg?logo=buy-me-a-coffee)](https://buymeacoffee.com/spirtosan)

**You talk; it remembers and nags.** SmartRemind is an Android reminder app with no forms. Say or
type *"remind me to take my pills at 8 and 8"* or *"not before the 7th, then bug me daily about the
dentist"*, and an AI assistant turns it into the right kind of reminder on the right schedule.

> **The LLM interprets intent. The engine owns time.** The assistant only proposes a structured
> reminder. A deterministic, unit-tested scheduling engine computes every fire time and arms every
> alarm. Reminders you've already created keep firing offline, even without an AI key or network.

## Download

The latest APK is on the [Releases page](https://github.com/spirtosan/smartremind/releases).
Android 8.0 (API 26) or newer.

## Features

- **Natural-language capture** by text or voice, in English, Bulgarian and Russian. The assistant
  replies in your language.
- **Eight reminder behaviors:**

  | Type | What it does | You might say… |
  |---|---|---|
  | EVENT | Fixed date/time + lead reminders | "dentist on the 24th at 3pm" |
  | ANNIVERSARY | Yearly date + lead time | "mom's birthday is March 4th" |
  | DEADLINE | Hard deadline + escalating reminders | "property tax is due end of October" |
  | WINDOW | Date not known yet → recurring check | "they'll announce the date in autumn" |
  | NAG | Repeats every N hours until done | "keep bugging me to call the dentist" |
  | RECURRING | Calendar grid or interval since last done; optional end date | "pills at 8 and 8", "Tue–Fri at 10:50, this week only" |
  | CONSUMABLE | Stock + dose → run-out warning | "30 pills, two a day, warn me 5 days before" |
  | SOMEDAY | No date; surfaces in review | "fix the shower tray eventually" |

  It also supports quick timers ("ping me in 2 hours").
- **AI proposes, you confirm:** new reminders appear as confirm cards with Undo. Corrections can
  become standing rules.
- **Lists:** shopping and packing checklists, edited by hand or via each list's own assistant chat
  ("add eggs", "bought the milk"). A list can be attached to a reminder, and its notification opens
  the list.
- **Reliable alarms:** a single-next-alarm scheduler with boot and timezone recovery and
  missed-alarm summaries. Done and Skip have a 5-second Undo, and completed reminders can be
  restored.
- **Your data:** stored locally in Room/SQLite with full JSON export and import. No accounts, no
  analytics, no Firebase.

## AI providers

The assistant can use **DeepSeek** or **Gemini**, switchable in settings. Enter your own API key in
the app.

**Recommended: DeepSeek.** In daily use it is much cheaper and much faster than Gemini, and it
understands reminders just as well. Get a key at [platform.deepseek.com](https://platform.deepseek.com),
then paste it in Settings and choose DeepSeek.

Your key is stored only on your phone. Each request sends just the text you typed or said to the
provider you chose.

For your own builds you can also bake in a Gemini key at build time through `local.properties`
(never do this for an APK you share):

```properties
GEMINI_API_KEY=your-key-here
```

## Build

Requirements: JDK 17+ and the Android SDK (compileSdk 36).

```sh
./gradlew assembleDebug        # Windows: .\gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## How it was built

SmartRemind is a collaboration between me and AI ([Claude](https://claude.ai)): I bring the idea and
make the product decisions, Claude writes the code and tests.

## Support the Project

If SmartRemind is useful to you, you can support its development:

<a href="https://buymeacoffee.com/spirtosan" target="_blank"><img src="https://cdn.buymeacoffee.com/buttons/v2/default-yellow.png" alt="Buy Me A Coffee" height="50"></a>

## License

SmartRemind is free software, released under the [GNU General Public License v3.0](LICENSE).
