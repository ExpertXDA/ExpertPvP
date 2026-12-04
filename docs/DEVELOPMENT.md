# Development

[English](#english) · [Русский](#русский)

## English

Use JDK 21 and the checked-in Gradle 9.2.1 Wrapper. On Windows, use an ASCII checkout path outside OneDrive for clean Gradle and Loom builds. Fabric dependencies are pinned in `gradle.properties` and `gradle.lockfile`.

| Command | Scope |
|---|---|
| `./gradlew build` | Compile, run JUnit, remap the Fabric JAR and produce a sources JAR in `build/libs/`. |
| `./gradlew runDuelOutcomeClientTest` | Local Minecraft tests with synthetic server messages and latency samples. Covers HUD, settings, end-of-match review, localization and playback of a local recording. |
| `./gradlew runReplayP0Test` | Check isolated replay rendering and live connection invariants in a local integrated world. |
| `./gradlew runMusicClientTest` | Test Windows media handling. With a matching active session, this can change playback and seek position. |
| `python -m unittest discover -s tools -p replay_p5_reference_test.py` | Run the independent Python checks for EPRB transport. |
| `python -m unittest discover -s tools -p test_replay_p1_reference_channels.py` | Run the independent Python checks for EPRJ combat, equipment and round indexes. |

Run `gradlew.bat` in place of `./gradlew` on Windows. The first dependency and Minecraft asset resolution needs access to the configured build repositories. Client tests require a graphical session and write their evidence under `verification/` or `evidence/`. The JAR targets Fabric 1.21.11 only.

### Windows media helper

The mod JAR packages the Windows x64 helper from `src/main/resources/assets/expertpvp/native/windows-x86_64/`. Build the same source from an **x64 Native Tools Command Prompt for Visual Studio** with the Windows 10 SDK and C++/WinRT headers installed.

```bat
native\music\build.cmd
```

The output is `native/music/ExpertMusicGsmtc.exe`. Replacing the packaged binary is a separate source change. Record the toolchain and SHA-256, check the helper protocol, then rebuild the mod JAR. [Third-party notices](../THIRD_PARTY_NOTICES.md) records the current binary's provenance and Windows runtime terms.

## Русский

Используй JDK 21 и Gradle Wrapper 9.2.1 из репозитория. Для чистых сборок Gradle и Loom на Windows используй каталог вне OneDrive с ASCII-путём. Версии Fabric закреплены в `gradle.properties` и `gradle.lockfile`.

| Команда | Что проверяет |
|---|---|
| `gradlew.bat build` | Компилирует код, запускает JUnit, собирает remapped JAR для Fabric и JAR исходников в `build/libs/`. |
| `gradlew.bat runDuelOutcomeClientTest` | Локальный Minecraft с тестовыми сообщениями сервера и замерами пинга. Проверяет HUD, настройки, обзор после матча, локализацию и открытие локальной записи. |
| `gradlew.bat runReplayP0Test` | Проверяет изолированный рендер реплея и сохранение игрового соединения во встроенном мире. |
| `gradlew.bat runMusicClientTest` | Проверяет интеграцию с медиасессиями Windows. При наличии подходящего плеера может менять воспроизведение и позицию. |
| `python -m unittest discover -s tools -p replay_p5_reference_test.py` | Запускает независимые Python-проверки транспорта EPRB. |
| `python -m unittest discover -s tools -p test_replay_p1_reference_channels.py` | Запускает независимые Python-проверки боевых событий, снаряжения и индекса раундов EPRJ. |

На Linux запускай `./gradlew`. Для первой загрузки зависимостей и ресурсов Minecraft нужен доступ к репозиториям сборки. Клиентские проверки запускаются в графической сессии, сохраняют результаты в `verification/` или `evidence/`. Собранный JAR предназначен для Fabric 1.21.11.

### Нативный музыкальный мост Windows

В JAR входит помощник Windows x64 из `src/main/resources/assets/expertpvp/native/windows-x86_64/`. Для сборки исходников открой **x64 Native Tools Command Prompt for Visual Studio** с Windows 10 SDK и заголовками C++/WinRT.

```bat
native\music\build.cmd
```

Результат сборки — `native/music/ExpertMusicGsmtc.exe`. Замена исполняемого файла в ресурсах оформляется отдельным изменением. Зафиксируй инструменты и SHA-256, проверь протокол помощника и пересобери JAR. Происхождение текущего файла и условия Windows runtime описаны в [уведомлениях о сторонних компонентах](../THIRD_PARTY_NOTICES.md).
