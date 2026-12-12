# Crony input bridge

Собственный мост ввода и вибрации CMOD. Гостевые Windows-игры вызывают обычные
XInput/DirectInput API, адаптеры читают состояние контроллера из общей памяти и
отправляют команды моторов на Android по UDP. Winebus, SDL и приватный ABI Wine
не используются.

## Файлы

| Файл | Назначение |
| --- | --- |
| `bridge.h` | Контракт CMP1/CHR1, структура `CmodPad`, константы и API моста |
| `bridge.c` | Транспорт, общий runtime процесса, worker, lease/heartbeat |
| `xinput.c` | Реализация XInput поверх `bridge.c` |
| `dinput.c` | Виртуальный P1-джойстик DirectInput 7/8 |
| `dinput_effects.c`, `dinput_effects.h` | Разбор и смешивание эффектов обратной связи |
| `snapshot.c` | JNI-писатель CMP1: Android → общая память |
| `*.def` | Явные имена и ординалы экспортов каждой DLL |
| `test/xinput_abi.c` | ABI smoke-тест реальных DLL (экспорты, ординалы) |

Один и тот же `bridge.c` собирается в 24 DLL: `xinput1_1`, `xinput1_2`,
`xinput1_3`, `xinput1_4`, `xinput9_1_0`, `xinputuap`, `dinput8`, `dinput` для
`x86`, `x64` и `arm64x`. Смешивать DLL из разных сборок нельзя: layout общего
runtime должен совпадать.

## Поток данных

1. Android публикует состояние P1 в файл CMP1 (256 байт): заголовок 64 байта и
   4 слота по 32 байта. Заголовок содержит magic `CMP1`, версию, flags
   `SESSION_ALIVE`/`ENABLED`, токен и UDP-порт. Слот защищён seqlock: номер
   packet всегда соответствует одному целому состоянию.
2. PE-адаптер открывает `CMOD_INPUT_FILE` только на чтение, проверяет токен,
   размер и flags. Краткий BUSY не считается отключением: используется
   последний стабильный снимок, пока сессия и токен живы.
3. `XInputSetState` и эффекты DirectInput формируют запрос моторов. `bridge.c`
   отправляет 32-байтовый пакет CHR1 на loopback-порт из окружения.
4. Ненулевой запрос продлевается каждые 500 мс; срок жизни пакета — 1500 мс.
   Нулевая команда отменяет только пару `(source, slot)`. После гибели гостя
   вывод истекает сам.

Пакет CHR1: magic `CHR1`, версия, тип (`HELLO`/`SET`/`BYE`), слот, токен,
PID, sequence, `low`, `high`, срок 1500 мс, источник (`XINPUT`/`DINPUT`).
Доставка UDP не подтверждается; потерянный финальный ноль ограничен lease.

## Окружение

| Переменная | Формат | Смысл |
| --- | --- | --- |
| `CMOD_INPUT_FILE` | путь | Файл CMP1 текущей сессии |
| `CMOD_INPUT_TOKEN` | 16 hex | Токен поколения сессии |
| `CMOD_INPUT_PORT` | 1..65535 | UDP-порт Android-приёмника |

Переменные выставляет `GameRumbleSession` перед запуском Wine. Новый запуск
получает новый файл и токен; активную сессию нельзя переиспользовать.

## XInput

- `XInputGetState`, `XInputSetState`, `XInputGetCapabilities`, `XInputEnable`
  и сопутствующие функции согласно своему `.def`.
- Все XInput aliases одного процесса делят enable, последний запрос, sequence
  и один worker. `XInputEnable(FALSE)` отдаёт нейтральный ввод и не стирает
  сохранённую команду; подтверждённое отключение контроллера очищает её.
- `XInputSetState(0, 0)` всегда отменяет прежний запрос.
- BUSY снимка и локальная ошибка `sendto` повторяются worker без ожидания
  обычного heartbeat.
- Ordinal 100 (`XInputGetStateEx`) отдаёт кнопку Guide отдельным wrapper.
- Audio GUID, battery и keystroke не синтезируются: возвращается корректный
  `ERROR_NOT_SUPPORTED`/`ERROR_DEVICE_NOT_CONNECTED`.
- Поддерживается один текущий геймпад (P1); остальные слоты отсутствуют.

## DirectInput

- Виртуальное устройство — один P1 gamepad: 6 осей (X/Y — левый стик,
  Rx/Ry — правый, Z/Rz — триггеры), 12 кнопок, POV.
- Поддерживаются Constant, Ramp, Sine, Square, Triangle, SawtoothUp/Down,
  наложение эффектов, gain, envelope, delay, duration, iterations и
  pause/continue.
- Направленная сила превращается в энергию вибрации; рулевой момент не
  воспроизводится.
- Не поддерживаются condition/custom effects, effect files, raw input, action
  mapping, aggregation, hardware escapes и аппаратные триггеры.
- Исходные игровые контроллеры скрываются, чтобы игра не видела второй P1.

## Общий runtime

Разные версии XInput и DirectInput могут жить в одном процессе. Их копии
`bridge.c` открывают один именованный control mapping процесса
(`Local\CMOD_INPUT_CHR1_PROCESS_<pid>`), поэтому sequence и запросы моторов
общие. Это Windows-mapping, а не CMP1. Первый handle не закрывается до выхода
процесса, иначе имя объекта исчезнет для следующих DLL.

`bridge.c` не содержит `DllMain`. Финальная остановка — `cmod_shutdown()` вне
загрузчика; освобождение устройства и истечение эффекта должны слать
`cmod_rumble(..., 0, 0, source)`, а не завершать общий транспорт.

## Сборка

APK собирается только через `assembleDebug.bat`. Он вызывает
`tools/build_cmod_input.ps1`, затем Gradle.

- Закреплённый LLVM-MinGW `20261202` (clang 23.1.7), не Android NDK clang.
- Компилятор и ZIP хранятся в постоянном кэше
  `%LOCALAPPDATA%\CronyX\toolchains`; путь можно переопределить через
  `CMOD_INPUT_TOOLCHAIN_CACHE` или `-CacheDirectory`. Уже скачанный ZIP из
  `C:\Temp\opencode` переносится в кэш копированием без повторной загрузки.
  После первой успешной распаковки следующие сборки используют готовый компилятор.
- Если исходники, компилятор и контрольные суммы 24 DLL не изменились,
  повторная сборка DLL пропускается. `-Force` принудительно пересобирает DLL.
- DirectInput-модули собираются с `-DCMOD_BRIDGE_SOURCE=2`.
- Готовые DLL и `manifest.json` с SHA256 публикуются в
  `app/src/main/assets/cmod-input/`.
- `snapshot.c` собирается Gradle/CMake как Android JNI-библиотека
  (`cmodinput`), а не как PE.

## Проверки

```powershell
python -I -B -X utf8 tools/test_cmod_input.py --java-home <JDK17> --timing
python -I -B -X utf8 tools/verify_cmod_input_apk.py <APK>
```

`tools/test_cmod_input.py` загружает настоящие PE DLL, проверяет ABI, UDP,
sequence, lease, BUSY, reconnect и replay через production Java. Отдельная
тестовая DLL проверяет повтор после ошибки `sendto`. `xinput_abi.c` можно
собрать вручную и прогнать против готовых DLL:

```powershell
x86_64-w64-mingw32-clang -std=c11 -O2 test/xinput_abi.c -o xinput_abi.exe
xinput_abi.exe <x64\xinput1_3.dll> <x64\xinput1_4.dll>
```

Физические моторы Android эти тесты не проверяют: нужен запуск на устройстве.

## Ограничения

Мост перехватывает только XInput и DirectInput. Windows.Gaming.Input, GameInput
и vendor/HID API требуют отдельных адаптеров. Универсальный перехват вибрации
всех игр не заявляется. Команды не синтезируются из нажатий клавиш, положения
газа или звука.

Пользовательская документация — `docs/GAME_RUMBLE.md`, отчёт о проверках —
`docs/GAME_RUMBLE_TEST_REPORT.md`.
