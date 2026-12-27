# Pocket Commander

Двухпанельный файловый менеджер для Android. Целевые устройства — игровые приставки, например Retroid Pocket Classic. Браузер рассчитан на геймпад, сенсорное управление выполняет вспомогательные функции.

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

## Релизная подпись

Для распространения через GitHub используется постоянный JKS вне каталогов Git и облачной синхронизации. Для новой рабочей станции восстановите существующий ключ. Создание другого ключа с тем же alias не сохраняет возможность обновления.

Эталон SHA-256 публичного сертификата Pocket Commander (RSA 3072, до 26.12.2076) — `6463510E6E69D1C46F9E20A5ECB79462B2FC24A7AF070F0E04E748A0BFC05602`. Сохраните отпечаток также отдельно от репозитория.

В корневом файле `keystore.properties`, исключённом из Git, укажите только `storeFile` (абсолютный путь к JKS с прямыми слешами) и `keyAlias=pocketcommander`. Пароли в этот файл не записывайте. Для Debug и Profileable он не нужен.

В интерактивном PowerShell 7 с настроенным JDK и локально доступными зависимостями выполните `./tools/assemble-release.ps1`. Введите пароль хранилища и пароль ключа. Если они совпадают, второй запрос можно пропустить клавишей Enter. Скрипт передаёт значения через временное окружение процесса сборки и очищает переменные после завершения. Используйте доверенный компьютер, без записи сеанса и отладочного логирования. Сборка выполняется без постоянного демона и кеша конфигурации.

Проверяйте конечный файл `app/build/outputs/apk/release/app-release.apk` средствами Android SDK Build Tools и PowerShell.

```powershell
$apk = 'app/build/outputs/apk/release/app-release.apk'
apksigner verify --verbose --print-certs $apk
aapt2 dump badging $apk
Get-FileHash -Algorithm SHA256 $apk
```

Сверьте отпечаток подписанта с сохранённым эталоном, пакет с `com.famicombro.pocketcommander`, версию с Gradle, отсутствие `application-debuggable`. Для каждого распространяемого обновления повышайте versionCode и сохраняйте подпись. При переходе с другой подписи, включая Debug или Profileable, заранее согласуйте перенос данных. Удаление приложения может уничтожить его настройки.

### Хранение и восстановление

1. Ограничьте доступ к основному JKS учётной записью владельца. Сохраните оба пароля в надёжном менеджере паролей отдельно от файла. Не отправляйте ключ или пароли в чат, Git и облако.
2. Скопируйте JKS на отдельный зашифрованный носитель. По чек-листу аудита подготовьте вторую независимую копию в другом защищённом месте. Храните носители отключёнными.
3. Сравните результаты `Get-FileHash -Algorithm SHA256` для основного файла и каждой копии локально. Для каждого файла запустите `keytool -list -v -storetype JKS -keystore <путь> -alias pocketcommander`, заменив заполнитель путём. Пароль вводите только по запросу keytool. Проверьте тип PrivateKeyEntry и совпадение SHA-256 сертификата с подписанным APK. Хеш файла JKS отличается от отпечатка сертификата.
4. Подтвердите доступность копий и паролей владельцу. При потере ключа остановите публикацию и восстановите его из проверенной копии.

[Подпись Android](https://developer.android.com/studio/publish/app-signing) · [apksigner](https://developer.android.com/tools/apksigner)

## Профилирование

Профилируемая сборка использует конфигурацию Release и локальную подпись Debug. В ней выключен отладчик и отсутствует Compose Debug Tooling. Явное разрешение профилирования через shell задано в отдельном манифесте profileable. Параметры существующих Debug и Release сохранены. R8 использует настройки Release для AndroidX и Kotlin.

```
.\gradlew.bat :app:assembleProfileable
```

APK находится в app/build/outputs/apk/profileable/app-profileable.apk.

Debug и Profileable используют общие `versionCode` и `versionName` из `app/build.gradle.kts`. Для установки поверх Debug сверить пакет, проверить, что номер сборки не ниже установленного, и сравнить отпечатки сертификатов. Если её APK отсутствует локально, узнать путь через adb shell pm path com.famicombro.pocketcommander и скопировать APK командой adb pull. Отпечаток выводит apksigner verify --print-certs. При совместимом versionCode и одинаковой подписи установить с сохранением данных:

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
