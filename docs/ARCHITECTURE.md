# ExpertPvP architecture

[English](#english) · [Русский](#русский)

## English

| Area | Responsibility and state |
|---|---|
| `core`, `input`, `platform` | Fabric entrypoint, ordered client ticks, input bindings and passive Minecraft observations. Client input is drained on the game thread. |
| `hud`, `awareness`, `visual`, `appearance` | Widget placement, food previews, warnings, glass rendering and appearance profiles. Screen overlays share the configured widget state. |
| `duel`, `timeline` | Server rules, preparation, rounds, match outcomes and a shared monotonic observation clock. PvP Legacy review opens after the lobby return when automatic review is enabled. |
| `modules`, `analytics`, `review` | Independent recording and analytics switches, per-match summaries, confidence, key moments and per-participant latency. A coverage gap or round change separates latency observations. |
| `replay` | Bounded capture, the EPRJ journal, scene reconstruction and separate rendering resources. Managed storage owns replay readers, retention and guarded file operations. |
| `music`, `native/music` | Optional control through Windows GSMTC using a bounded child-process protocol. Java owns the session selection and process lifecycle. |

### Compatibility and local data

- The Fabric mod is a client entrypoint for Minecraft 1.21.11. Its Java packages are internal. User-facing contracts include keybindings, JSON settings and duel profiles, and replay transport.
- `config/expertpvp/` holds HUD, appearance, module and duel preferences. Duel Studio message captures are under `config/expertpvp/recordings/`. Keep its chat and server data private when sharing captures.
- Managed match recordings live under `expertpvp/replays/` in the game instance. EPRJ is the journal. EPRB is the ExpertPvP transport bundle for import and export. Coverage, time, entity and block data are recorded observations. Anonymized export can retain linkable identifiers. Review your export scope before sharing.
- Replay views own their camera and GPU resources. The active game camera, level and server simulation continue independently.
- Analytics and recording are independently opt-in. A review without a saved recording can still display the available summary. A replay without analytics can still be viewed.
- Replay retention and filesystem protection are platform-dependent. Windows x64 is the tested managed-storage platform. The client can report a blocked operation when required filesystem guarantees are unavailable.
- ExpertMusic's sources, media metadata and commands are available only as exposed through the selected Windows media session. Its decorative waveform is an animation.

## Русский

| Область | Ответственность и состояние |
|---|---|
| `core`, `input`, `platform` | Вход Fabric, порядок клиентских тиков, привязки и наблюдения из Minecraft. Нажатия обрабатываются в игровом потоке. |
| `hud`, `awareness`, `visual`, `appearance` | Размещение виджетов, прогноз еды, предупреждения, стекло и профили оформления. Игровой HUD и его вариант в меню используют общие настройки виджетов. |
| `duel`, `timeline` | Правила серверов, подготовка, раунды, результат матча и общая монотонная шкала событий. На PvP Legacy автоматический обзор открывается после возврата в лобби. |
| `modules`, `analytics`, `review` | Независимые настройки аналитики и записи, сводки, оценка надёжности, ключевые моменты и пинг участников. Разрывы наблюдений и смена раунда разделяют точки пинга. |
| `replay` | Ограниченный захват, журнал EPRJ, восстановление сцены и собственные ресурсы рендера. Управляемое хранилище отвечает за читателей, срок хранения и защищённые файловые операции. |
| `music`, `native/music` | Дополнительное управление через Windows GSMTC по ограниченному протоколу дочернего процесса. Java отвечает за выбор медиасессии и жизненный цикл процесса. |

### Совместимость и локальные данные

- ExpertPvP загружается как клиентский Fabric-мод для Minecraft 1.21.11. Java-пакеты внутренние. Пользовательские контракты включают привязки, JSON-настройки, профили дуэлей и перенос записей.
- В `config/expertpvp/` лежат настройки HUD, оформления, модулей и дуэлей. Записи сообщений Студии дуэлей находятся в `config/expertpvp/recordings/`. Перед передачей таких записей проверь данные чата и сервера.
- Управляемые записи матчей лежат в `expertpvp/replays/` внутри игрового экземпляра. EPRJ — журнал. EPRB — пакет ExpertPvP для импорта и экспорта. В записи есть фактически наблюдавшиеся данные мира, сущностей и событий. Обезличенный экспорт может сохранить связываемые идентификаторы. Перед передачей проверь выбранный режим экспорта.
- Плеер владеет собственной камерой и ресурсами GPU. Камера, мир и симуляция живой игры работают независимо.
- Аналитика и запись включаются отдельно. Сводка может быть доступна без сохранённого реплея, а реплей — без аналитики.
- Срок хранения и защита файлов зависят от платформы. Управляемое хранилище проверяется на Windows x64. Без необходимых гарантий файловой системы операция может быть заблокирована.
- ExpertMusic получает данные и команды, которые предоставляет выбранная медиасессия Windows. Движение декоративной волны создаётся анимацией.
