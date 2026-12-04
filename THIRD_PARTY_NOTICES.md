# Third-party notices

[English](#english) · [Русский](#русский)

## English

ExpertPvP code, shaders, artwork and sounds are covered by the [ExpertPvP license](LICENSE). Third-party components retain the terms listed below.
No third-party visual library is bundled into the ExpertPvP JAR.
The source archive includes Gradle Wrapper. The corresponding Gradle 9.2.1 distribution's
license and notices are preserved in `licenses/Gradle-LICENSE.txt` and `licenses/Gradle-NOTICE.txt`.
The notices describe the broader Gradle distribution; those listed libraries are not thereby
embedded into the ExpertPvP runtime JAR.

| Component | Version / role | License / primary source |
|---|---|---|
| Fabric Loader | 0.18.4, runtime | Apache-2.0 — https://github.com/FabricMC/fabric-loader |
| Fabric API | 0.141.1+1.21.11, external runtime dependency | Apache-2.0 — https://github.com/FabricMC/fabric |
| Fabric Loom | 1.14.10, build only | MIT — https://github.com/FabricMC/fabric-loom |
| Gradle Wrapper / Gradle | 9.2.1, build only | Apache-2.0 — https://github.com/gradle/gradle |
| Minecraft / Mojang mappings | 1.21.11, external game and build metadata | Mojang/Microsoft terms; not redistributed in project archives |
| Gson | Game-provided JSON library | Apache-2.0 — https://github.com/google/gson |
| SLF4J | Game-provided logging API | MIT — https://www.slf4j.org/license.html |
| JUnit Jupiter / Platform | 5.11.4 / 1.11.4, tests only | EPL-2.0 — https://github.com/junit-team/junit5 |
| Mixin / MixinExtras | Loader-provided runtime, not separately embedded | MIT — https://github.com/SpongePowered/Mixin ; https://github.com/LlamaLad7/MixinExtras |
| LWJGL | Game-provided GLFW and OpenGL bridge | BSD-3-Clause — https://github.com/LWJGL/lwjgl3 |
| JNA / JNA-platform | 5.17.0, game-provided Windows file-handle API bridge; not embedded in ExpertPvP | Apache-2.0 OR LGPL-2.1-or-later; the Apache-2.0 option is used — https://github.com/java-native-access/jna/blob/5.17.0/LICENSE |

The optional compatibility test downloads are pinned by checksum in
`verification/compatibility-mods.lock.json`. Their JARs are not distributed with ExpertPvP.
Sodium, ImmediatelyFast, Entity Culling, Iris and Mod Menu retain their authors' licenses.

Audio probes use SoundCard (BSD-3-Clause), NumPy (BSD-3-Clause) and FFmpeg (license depends
on installed build); screenshot analysis uses Pillow (HPND). These are test tools only,
not runtime dependencies or bundled native libraries.

Minecraft item/effect/heart sprites and sounds are used through the game runtime. They are not copied
into ExpertPvP assets. Captured screenshots/video/audio are test evidence, not an asset pack.

The optical material is an original implementation informed by general rendering techniques and
Apple's publicly described Liquid Glass principles. It does not embed Apple code or assets and is
not an Apple framework or an official Apple/Mojang/PvP Legacy product.

The published PvP Legacy Utils 1.2.0 source (AndyRusso/pvplegacyutils, commit
`d130d49c72930401c715cc7ca3016445037d1e41`) was inspected to understand server message
semantics and the distinction between invitations, preparation and actual round start.
No implementation code or assets from that GPL project are copied or bundled here.
ExpertPvP's detector, recorder, timeline UI and light effect are independently implemented.

The eight custom duel notification sounds are original procedural syntheses rendered with
ExpertSound 0.30.1 using project-authored recipes in `sound-design/recipes/`. They contain no
third-party audio samples. Renderer and Python dependencies are not included in the runtime JAR.

ExpertReplay was developed against ExpertPvP's own format and the Minecraft and Fabric APIs. ReplayMod, ReplayStudio and Iustitia served as research references. Their implementations and assets are absent from this distribution.

The Windows x64 `ExpertMusicGsmtc.exe` is built from the project-authored `native/music/main.cpp`. The current packaged SHA-256 is `9194c7e444b3aa3c37109fb0d86de0564c9321b84b4303cc6bdf9eadd14bcd89`. The helper calls the Windows media session API and links the MSVC runtime statically using `/MT`. Microsoft SDK and runtime components retain their applicable terms. Distribution of the helper is subject to those terms. [Windows GSMTC API](https://learn.microsoft.com/en-us/uwp/api/windows.media.control.globalsystemmediatransportcontrolssessionmanager) · [Visual Studio redistribution](https://learn.microsoft.com/en-us/visualstudio/releases/2022/redistribution)

## Русский

На код, шейдеры, эмблему и звуки ExpertPvP распространяется [лицензия ExpertPvP](LICENSE). Условия сторонних компонентов указаны отдельно.

Fabric Loader, Fabric API, Fabric Loom, Minecraft, системные библиотеки игры, Gradle и JUnit перечислены в таблице выше с их ролями и лицензиями. Сборочный Wrapper и уведомления Gradle лежат в `gradle/wrapper` и `licenses`. Пакеты Fabric API и игры устанавливаются отдельно. Дополнительные моды для проверок совместимости перечислены в `verification/compatibility-mods.lock.json`.

Экранный материал использует оригинальную реализацию на основе общих принципов рендера и публично описанной идеи Liquid Glass. Иконки и игровые звуки Minecraft загружаются средствами самой игры. Для правил PvP Legacy изучались серверные сообщения и их обработка в PvP Legacy Utils. ReplayMod, ReplayStudio и Iustitia использовались как исследовательские источники. Реализация, кодеки и ресурсы ExpertPvP разработаны отдельно.

Помощник `ExpertMusicGsmtc.exe` собирается из собственного `native/music/main.cpp`. Хеш упакованного файла указан выше. Помощник обращается к медиасессиям Windows и статически линкует рантайм MSVC через `/MT`. На компоненты Microsoft распространяются отдельные условия. [Windows GSMTC](https://learn.microsoft.com/en-us/uwp/api/windows.media.control.globalsystemmediatransportcontrolssessionmanager) · [Распространение компонентов Visual Studio](https://learn.microsoft.com/en-us/visualstudio/releases/2022/redistribution)
