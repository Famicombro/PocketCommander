# Pocket Commander

Двухпанельный файловый менеджер для Android. Основное устройство — Retroid Pocket Classic. Браузер рассчитан на геймпад и сенсорное управление на консолях, телефонах и планшетах.

## Окружение

- Android Studio или терминал. Установи Android SDK Platform 37 и настрой путь к Android SDK через Android Studio или локальный `local.properties`.
- Системные требования приложения — Android 8.0 и новее, `minSdk 26`. `compileSdk` и `targetSdk` равны 37.
- Модуль `app` использует Kotlin, Jetpack Compose и Material 3. Пакет приложения — `com.famicombro.pocketcommander`.
- Сборка использует Gradle Wrapper 9.6.0 и AGP 9.5.3. Для демона Gradle в проекте задан JDK 25. Уровень совместимости Java-кода — 11. Точные версии зафиксированы в `gradle/` и `app/build.gradle.kts`.
- Для JNI-переноса установи Android NDK r28c (28.2.13676358) и CMake 3.22.1 из SDK Manager. AGP может установить их автоматически после принятия лицензий. [Установка компонентов Android SDK](https://developer.android.com/studio/projects/install-ndk).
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

## Профилирование

Профилируемая сборка использует конфигурацию Release и локальную подпись Debug. В ней выключен отладчик и отсутствует Compose Debug Tooling. Явное разрешение профилирования через shell задано в отдельном манифесте profileable. Параметры существующих Debug и Release сохранены. R8 использует настройки Release для AndroidX и Kotlin.

```
.\gradlew.bat :app:assembleProfileable
```

APK находится в app/build/outputs/apk/profileable/app-profileable.apk.

Для установки поверх Debug сверить пакет, versionCode и отпечаток сертификата с установленной версией. Если её APK отсутствует локально, узнать путь через adb shell pm path com.famicombro.pocketcommander и скопировать APK командой adb pull. Отпечаток выводит apksigner verify --print-certs. При совместимом versionCode и одинаковой подписи установить с сохранением данных:

```
adb install -r app/build/outputs/apk/profileable/app-profileable.apk
```

При несовпадении сертификатов оставить установленную сборку на устройстве. Документация [adb](https://developer.android.com/tools/adb) и [подписи APK](https://developer.android.com/studio/publish/app-signing).

На подключённом устройстве с Android 10 или новее запустить Pocket Commander. В Android Studio открыть View → Tool Windows → Profiler, выбрать процесс com.famicombro.pocketcommander и запустить задачу System Trace с подключением к работающему процессу. Для записи Java/Kotlin-аллокаций или снимка кучи использовать Debug. [Руководство Android Studio Profiler](https://developer.android.com/studio/profile).

## Документы

- [AGENTS.md](AGENTS.md) и [PROGRESS.md](PROGRESS.md) — обязательный минимум для агента.
- [SPEC.md](SPEC.md) — возможности приложения, технические контракты и карта кода.
- [ROADMAP.md](ROADMAP.md) — этапы и статус приёмки.
- [CONTROLLER_DIAGNOSTICS.md](CONTROLLER_DIAGNOSTICS.md) — раскладки, аппаратные наблюдения и диагностика.
