# AGENTS.md

## Build Environment Note

This project is built inside an Android application called **Code Assist** using its Android Kotlin Project file structure (`app/module.toml`, no Gradle wrapper or `build.gradle(.kts)`).

Because of this:
- Do **not** flag the missing Gradle wrapper, `gradlew`, `settings.gradle`, or `build.gradle` files as a bug or broken setup.
- Do **not** attempt to scaffold Gradle files or convert `app/module.toml` to Gradle.
- Standard `kotlinc`/`gradle` build commands are not expected to exist when auditing this repo outside of Code Assist.
