# SprocketsCache

Kotlin Multiplatform ready read-through cache library + test app (Gradle Kotlin DSL, version catalog in `gradle/libs.versions.toml`). Package: `com.tsarsprocket.testapp`. No tests, CI, linters, or formatters are configured yet.

## Modules
- `:sharedLogic` – KMP library (targets: `jvm`, `android`, `iosArm64`, `iosSimulatorArm64`; static framework `SharedLogic`). Non-UI code; `expect/actual` `Platform` in `commonMain` / `androidMain` / `iosMain` / `jvmMain`.
- `:sharedUI` – Compose Multiplatform library (targets: `jvm`, `android` only; **no iOS target**, despite what the README says). `api`-exports `:sharedLogic`. Entry composable is `App()` in `commonMain`.
- `:androidApp` – Android application (`MainActivity`), depends on `:sharedUI`.
- `:desktopApp` – JVM Compose desktop app (`main.kt`, mainClass `com.tsarsprocket.testapp.MainKt`), depends on `:sharedUI`.
- `iosApp/` – Xcode project, not a Gradle module. It is native SwiftUI and imports only `SharedLogic` (not Compose UI). Its Xcode build phase runs `./gradlew :sharedLogic:embedAndSignAppleFrameworkForXcode`. Needs `TEAM_ID` in `iosApp/Configuration/Config.xcconfig`.

## Commands
- Android: `./gradlew :androidApp:assembleDebug`
- Desktop: `./gradlew :desktopApp:run` (hot reload: `./gradlew :desktopApp:hotRun --auto`)
- Shared module JVM tests: `./gradlew :sharedLogic:jvmTest :sharedUI:jvmTest`
- Android host tests use `withHostTest` (`:<module>:testAndroidHostTest`); `:sharedUI` also has an Android device test (instrumented) with `AndroidJUnitRunner`. Verify task names with `./gradlew :<module>:tasks` before relying on them.
- iOS can only be built from Xcode on macOS; don't try to build it from Linux/WSL.

## Gotchas
- The Android modules use AGP 9 with the `com.android.kotlin.multiplatform.library` plugin: configure Android inside `kotlin { android { ... } }`, not a top-level `android {}` block (only `:androidApp` uses the classic `android {}` block).
- Root `build.gradle.kts` only declares plugins with `apply false`; add new plugins to the catalog and there.
- Java/JVM target is 11 everywhere. Gradle config cache and build cache are enabled (`gradle.properties`), so non-cacheable build logic may need adjusting.
- `local.properties`, `.idea`, `.gradle`, `.kotlin`, `build/` are gitignored; `local.properties` holds the machine-specific Android SDK path.
- Repo lives on a Windows drive (`/mnt/d`) under WSL; Gradle runs may be slow.

## Agent workflow (human-in-the-middle)

Roles live in `.opencode/agents/` (architect, developer, reviewer, qa); slash commands in `.opencode/commands/`. Switch roles with Tab or let the command pick the agent.
Flow: `/req <text>` -> `/develop` -> `/qa` -> `/review` -> `/fix-review` (repeat review as needed) -> `/test`.
Workflow documents in `docs/`: `SPEC.md`, `TEST-SPEC.md` (Architect), `DEVELOP-TASK.md`, `TEST-TASK.md` (Architect), `REVIEW-ISSUES.md` (Reviewer; absent = no open issues).
Rules: only the Architect edits specs/tasks; only the Reviewer writes review issues; the Developer never edits tests or docs (exception below); QA only edits tests (implementation changes only if
technically required
to run tests); the Reviewer never edits code. Nobody commits or pushes unless the human asks.
Exception: the Developer and QA stage (`git add <explicit paths>`) every source file they newly create, so new files are under version control; they never use `git add -A/./-u/-f` and never commit.
Exception: on `/fix-review` the Developer inserts a "Developer comment" (fixed / not fixed / disputed, and how) after each issue in `docs/REVIEW-ISSUES.md`, without changing any existing text of the
file.
On the next `/review` the Reviewer reads these comments before replacing the file, closes verified issues, and re-raises (with the original ID and a `Previous round` line) those not truly resolved.
The library under development is in the `:cache` module (Android + iOS targets, no JVM target; host tests: `:cache:testAndroidHostTest`).
