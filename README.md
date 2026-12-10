# Pocket Commander

Двухпанельный файловый менеджер для Android. Основное устройство — Retroid Pocket Classic. Браузер рассчитан на геймпад и сенсорное управление на консолях, телефонах и планшетах.

## Окружение

- Android Studio или терминал. Установи Android SDK Platform 37 и настрой путь к Android SDK через Android Studio или локальный `local.properties`.
- Системные требования приложения — Android 8.0 и новее, `minSdk 26`. `compileSdk` и `targetSdk` равны 37.
- Модуль `app` использует Kotlin, Jetpack Compose и Material 3. Пакет приложения — `com.famicombro.pocketcommander`.
- Сборка использует Gradle Wrapper 9.6.0 и AGP 9.5.3. Для демона Gradle в проекте задан JDK 25. Уровень совместимости Java-кода — 11. Точные версии зафиксированы в `gradle/` и `app/build.gradle.kts`.
- При первом запуске сборки могут потребоваться доступ к репозиториям Gradle и установка SDK и JDK. Локальные настройки, кэши и APK в Git не входят.

## Сборка и проверки

Из корня проекта в PowerShell:

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:lintDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

Debug APK — `app/build/outputs/apk/debug/app-debug.apk`. Для инструментальных тестов нужен подключённый Android или запущенный эмулятор. Выбирай проверки по задаче. Для отдельного класса тестов добавь к `:app:testDebugUnitTest` аргументы `--tests '*ИмяКласса'`. На Linux и macOS используй `./gradlew`.

## Документы

- [AGENTS.md](AGENTS.md) и [PROGRESS.md](PROGRESS.md) — обязательный минимум для агента.
- [SPEC.md](SPEC.md) — возможности приложения, технические контракты и карта кода.
- [ROADMAP.md](ROADMAP.md) — этапы и статус приёмки.
- [CONTROLLER_DIAGNOSTICS.md](CONTROLLER_DIAGNOSTICS.md) — раскладки, аппаратные наблюдения и диагностика.
