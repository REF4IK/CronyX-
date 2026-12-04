# NeuralScale: контракт нативного слоя

Источник: `Winlator-NeuralScale-5.0/app/src/main/cpp/fsr4npu/` и соседний
`fsr4npu_win/`. Исходный вложенный форк не изменяется. Его `LICENSE` и
`THIRD_PARTY_NOTICES.txt` сохраняют сведения о происхождении и лицензиях.

## Сборка

- CMake-цель: `VkLayer_winlator_fsr4_npu`, результат:
  `libVkLayer_winlator_fsr4_npu.so` для Android arm64-v8a.
- Подключение в родительской сборке: `add_subdirectory(fsr4npu)`.
- Зависимости: заголовки Vulkan/Android из NDK, `android`, `log`, `dl`, `m`.
  Линковки с `libvulkan.so` нет: используется dispatch следующего слоя.
- `-Bsymbolic` сохраняет собственные адреса Vulkan entry points при negotiation;
  `--no-undefined` проверяет полноту линковки.
- QNN загружается через `dlopen`; SDK QNN не нужен для компиляции.
- Feature-injection использует собственные копии структур с известным точным
  размером. При неизвестном узле `pNext` вся цепочка игры передаётся без
  feature/extension-injection; причина начального статуса —
  `opaque_feature_chain`. Неизвестные структуры не копируются и не изменяются.
  Возможности backend в этом случае намеренно ограничены.
- Aggregates Vulkan11/12/13 не дополняются отдельными promoted-структурами тех
  же фич. Если расширенная конфигурация не создала устройство, повтор использует
  исходные features и сохранённую начальную позицию downstream loader-link;
  начальная причина статуса — `original_features_fallback`.
- GLSL/Python-утилиты перенесены как исходники. Эта CMake-цель не генерирует
  пакеты весов, SPIR-V и Windows DLL и не копирует их в assets/jniLibs.
- `fsr4_builtin.c/.h` сохранены из источника, но, как и там, не включены в цель.
- Каталог допускает отдельный CMake configure/build с Android toolchain,
  `ANDROID_ABI=arm64-v8a`, `ANDROID_PLATFORM=android-26`.

## Установка и пути

- Имя Vulkan-слоя: `VK_LAYER_WINLATOR_fsr4_npu`.
- Менеджер запуска устанавливает библиотеку и один манифест в гостевой
  `usr/share/vulkan/implicit_layer.d/`. `library_path` должен быть абсолютным
  Android-путём к существующей доступной arm64-библиотеке.
- Не регистрировать ту же библиотеку одновременно в explicit и implicit layers
  и не добавлять повторно в `VK_INSTANCE_LAYERS`.
- Для implicit-манифеста используется `disable_environment` с
  `WINLATOR_FSR4_DISABLE_LAYER=1`; сам слой не заменяет проверку загрузчика.
- Запуск обязан передать `WINLATOR_FSR4_DIR` с реальным app-private каталогом
  ассетов. Совместимый запасной ключ: `DM_FSR4_DIR`. Унаследованный жёсткий
  default рассчитан только на Android user 0; для других пользователей нужен
  явный путь от `Context.getFilesDir()`.
- `WINLATOR_FSR4_NATIVELIB_DIR` указывает на доступный каталог QNN-библиотек.
  QNN и DSP/ADSP-файлы, wpack и SPIR-V устанавливает отдельный менеджер ассетов.
- NPU не считается доступным по одному имени GPU: проверяются SoC/GPU,
  skeleton v79/v81 и пакет весов. Успешная проверка не гарантирует успешный
  FastRPC/QNN runtime; фактический результат отражается в статусе.
- Препроцессор и GPU-backend также требуют совместимые SPIR-V/веса. Наличие
  `.so` само по себе не означает работающий FSR или NPU.

## Управление и статус

- `WINLATOR_FSR4_CTRL_FILE`: текстовый файл управления, перечитывается примерно
  каждые 100 мс. Ключи: `enabled`, `backend` (совместимо `engine`), `npu_sync`,
  `sharpness` (0..1), `fps_limit` (0..1000), `anti_throttle`,
  `thermal_headroom`, `batt_temp_c`.
- `WINLATOR_FSR4_STATUS_FILE`: абсолютный доступный для записи путь. Родительский
  каталог создаёт менеджер. Статус публикуется через уникальный временный файл
  в том же каталоге и атомарный `rename`, с проверкой ошибок записи.
- Формат статуса сохранён: `key=value`, включая `layer`, `enabled`, `active`,
  `npu`, `backend`, `backend_tag`, `reason`, `render`, `output`, `gpu_us`,
  `htp_us`, `dispatches`, `ts_ms`. Внутри процесса записи сериализованы.
- `ts_ms` — Unix wall-clock, миллисекунды (`CLOCK_REALTIME`), совместим с
  `System.currentTimeMillis()`. Статус обновляется по активности слоя, обычно
  не чаще раза в 250 мс; это не фоновый heartbeat после остановки игры.
- `layer=1` означает загруженный слой, а не активный апскейл. Для HUD проверять
  свежесть `ts_ms`, `active`, `npu` и `reason`; старый файл не считать активностью.
- Pacer heartbeat (`WINLATOR_PACER_HB_FILE`) также публикуется атомарно: новый
  уникальный regular-файл 0600, `O_EXCL|O_NOFOLLOW|O_CLOEXEC|O_NONBLOCK`, затем
  `rename`. Существующий путь не открывается и не обнуляется, даже если это
  symlink, hard link или FIFO.
- Протокол bridge/layer: `fsr4_seam_proto.h`, версия 3, mailbox 8192 байта,
  четыре слота. Пары bridge DLL и слоя должны использовать этот протокол.

## Ограничение VRAM

- По умолчанию свойства памяти драйвера не меняются.
- Только `WINLATOR_FSR4_VRAM_OVERRIDE=1` включает лимит из
  `WINLATOR_FSR4_VRAM_MB`, либо совместимого `WRAPPER_VMEM_MAX_SIZE`.
- Принимается строго целое число 512..65536 MiB. Значения с мусором,
  переполнением или знаком игнорируются.
- Значение ограничивает device-local heap и доступный budget сверху; никогда
  не увеличивает реальные размеры/budget и не уменьшает фактический heapUsage.
  Лимит не резервирует RAM и не защищает от всех ошибок нехватки памяти.

## Windows bridge

`../fsr4npu_win/build_win_dlls.ps1` требует MinGW-w64 x86_64 и проверяет ошибки
каждой компиляции до создания DLL-алиасов. Для локальной проверки без записи
в assets можно передать `-OutputDirectory C:\Temp\opencode\fsr4-bridge-check`;
`-Compiler` позволяет явно задать путь компилятора.

Runtime на Android, поведение конкретных игр и согласованность бинарных пакетов
требуют отдельной проверки на устройстве. Перенос не меняет Wine/Box64/XServer
или код рендера приложения.
