# Repository Guidelines

## Project Structure

OrienteeringMod is a Fabric mod for Minecraft Java 26.3. Shared Kotlin code lives in
`src/main/kotlin/com/poamc/orienteeringmod/`. Use
`race/` for scoring and persistence, `game/` for commands and block interactions, `map/` for paper coordinates, and
`cartography/` for terrain surveys.

Keep the HUD, screens, and rendering in `src/client/` so the dedicated server can load shared classes. Place Java mixins
in the matching source set and register them in its mixin JSON. Under `src/main/resources/`, `assets/orienteeringmod/`
holds models and translations, and `data/orienteeringmod/` holds loot tables.

## Build and Local Development

Use JDK 25 and the Gradle wrapper from the repository root.

- `./gradlew build` runs checks and writes the mod JAR to `build/libs/`. GitHub Actions runs this command on pushes and
  pull requests.
- `./gradlew test` runs the unit suite. Use `./gradlew test --tests '*ClassicRaceTest'` to run just the classic scoring
  tests.
- `./gradlew runClient` starts a development client. `./gradlew runServer` starts a dedicated server.

## Coding Style

Use IntelliJ IDEA’s formatter with four spaces for Kotlin and Java and two for JSON. Use braces for control-flow
branches, `UpperCamelCase` for types, and `lowerCamelCase` for functions and properties. Use `snake_case` for resource
IDs such as `orienteeringmod:course_map`. Preserve race file keys such as `cplist` with `@SerialName` when renaming
Kotlin properties.

## Testing Guidelines

Mirror the production package under `src/test/kotlin/`. Use `kotlin.test` with JUnit 4. Match the file and class names,
as in `ClassicRaceTest.kt` and `ClassicRaceTest`, and name each test for the behavior it verifies. Gradle checks test
results without a minimum coverage percentage. The individual, relay, and team tests read match seeds and rosters
directly from `examples/`.

For scoring changes, check both qualification and recorded splits. In `classic-demo`, a runner who punches
`32 → 31 → 32` and finishes on time should qualify. The first `32` should still appear in the
splits. [In-game walkthrough](README.md#运行示例比赛)

## Commits and Pull Requests

For initial commits, use a short imperative subject such as `Preserve split times after reload`. In a pull request,
describe the behavior change, link any related issue, and list the tests or demo steps you ran. Include a screenshot for
changes to the HUD or map rendering.
