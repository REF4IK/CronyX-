# Vitro: локальный модуль Compose 1.7.8

Исходники настоящего Vitro `v0.1.0`, commit
`3384d0432dc2a7fe69804873f607af941c2d1088`:
https://github.com/itshedimisawi/vitro

Модуль подготовлен под существующие AGP `8.1.1`, Kotlin и Compose compiler
plugin `2.2.21`, Compose BOM `2025.02.00` (Compose `1.7.8`), compileSdk `34`,
minSdk `26`, Java/JVM `17`. `targetSdk` задаёт приложение; модуль его не меняет.
Сборка и проверка на устройстве при подготовке не запускались.

Опубликованный AAR `io.github.itshedimisawi:vitro:0.1.0` не подключать вместе
с этим модулем: он требует minCompileSdk `37`, Compose `1.12.1`, а его POM
экспортирует Kotlin stdlib `2.4.21`. Более ранних опубликованных версий нет
в Maven Central на дату проверки `2026-11-30`.

## Подключение владельцем приложения

В существующий `settings.gradle` добавить:

```groovy
include ':vitro'
```

В `dependencies` приложения добавить:

```groovy
implementation project(':vitro')
```

Внешние настройки проекта этим модулем не менялись. Плагин Android library
доступен из уже загруженного корневого AGP; Kotlin-плагины и версии Compose /
coroutines берутся из существующего `libs.versions.toml`.

## Публичные импорты

```kotlin
import io.github.itshedimisawi.vitro.Glass
import io.github.itshedimisawi.vitro.GlassAppearance
import io.github.itshedimisawi.vitro.GlassBackdrop
import io.github.itshedimisawi.vitro.GlassEffectState
import io.github.itshedimisawi.vitro.LocalGlassDarkTheme
import io.github.itshedimisawi.vitro.glassBackdrop
import io.github.itshedimisawi.vitro.glassEffect
import io.github.itshedimisawi.vitro.glassEffectContainer
import io.github.itshedimisawi.vitro.rememberGlassBackdrop
import io.github.itshedimisawi.vitro.rememberGlassEffectState
import io.github.itshedimisawi.vitro.scrollEdgeEffect
```

Основные сигнатуры upstream сохранены:

```kotlin
@Composable fun rememberGlassBackdrop(): GlassBackdrop
fun Modifier.glassBackdrop(backdrop: GlassBackdrop): Modifier
fun Modifier.glassEffect(
    backdrop: GlassBackdrop,
    glass: Glass = Glass.Regular,
    shape: CornerBasedShape = CircleShape,
    state: GlassEffectState? = null,
    interactionSource: InteractionSource? = null,
): Modifier
@Composable fun rememberGlassEffectState(): GlassEffectState
```

Доступны `Glass.Regular`, `Glass.Clear`, `Glass.Identity`,
`Glass.Regular.interactive()`, `.tint(color)`, `.dimmed()`, `.copy(...)`.
Форма — `CornerBasedShape`, например `RoundedCornerShape(26.dp)`.

## Отдельные wallpaper и scene sources

Создать два разных `rememberGlassBackdrop()`. Каждый source-модификатор
ставить ровно на один узел. Регистрируется только содержимое после него.

```kotlin
val wallpaper = rememberGlassBackdrop()
val scene = rememberGlassBackdrop()

Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxSize().glassBackdrop(scene)) {
        Image(
            painter = wallpaperPainter,
            contentDescription = null,
            modifier = Modifier.fillMaxSize().glassBackdrop(wallpaper),
            contentScale = ContentScale.Crop,
        )
        // Карточки — соседи wallpaper Image. Их источник — только wallpaper.
        ScreenContent(cardBackdrop = wallpaper)
    }
    // Навигация — вне scene source, поэтому не захватывает сама себя.
    BottomNavigation(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .glassEffect(scene, shape = RoundedCornerShape(28.dp)),
    )
}
```

`ScreenContent` и `BottomNavigation` выше — обозначения компонентов хоста.
Самозахват исключается структурой: не ставить wallpaper source на родителя
карточек, а scene source — на родителя его нижней навигации.

Размер и внешние отступы задавать до `glassEffect`, внутренние — после:
`Modifier.size(48.dp).glassEffect(wallpaper).padding(12.dp)`.
Фоновая заливка, которую нужно захватить, идёт после source-модификатора:
`glassBackdrop(backdrop).background(color)`.
Непрозрачный `Surface`/`Card` поверх эффекта закроет стекло.

## Dialog / ModalBottomSheet: явный fallback

Этот backport поддерживает replay backdrop только внутри одного Compose root.
Разные `ComposeView` даже в одном Android window тоже считаются несовместимыми.
Перед любой относительной конвертацией проверяется совпадение root. Уход
исходника из дерева также безопасно отключает эффект. Межоконные screen-space
преобразования и replay GraphicsLayer в чужом owner намеренно не реализованы.

Новое наблюдаемое свойство `GlassEffectState.isBackdropAvailable` изначально
`false`, становится `true` после успешного размещения с совместимым backdrop.
Это доступность источника и координат, не подтверждение выполнения GPU shader.
`Glass.Identity`, другой root/window, отсоединённый source и software canvas
дают `false`; эффект пропускается, содержимое компонента рисуется как обычно.

Для activity source в `GlassAlertDialog`/`ModalBottomSheet` оставить резервную
заливку. Модификатор стекла сохранять и при fallback, чтобы он мог восстановиться:

```kotlin
val state = rememberGlassEffectState()
val shape = RoundedCornerShape(26.dp)
Box(
    Modifier
        .glassEffect(wallpaper, shape = shape, state = state)
        .background(
            if (state.isBackdropAvailable) Color.Transparent else fallbackColor,
            shape,
        )
        .padding(24.dp),
) {
    DialogContent()
}
```

`fallbackColor` должен обеспечивать читаемый фон. В отдельном window флаг
останется `false`. Настоящее стекло там возможно с отдельным source внутри
того же диалогового root (например, заново нарисованными обоями), либо если
оверлей находится в том же root, что и activity source. Автоматического
захвата activity, SurfaceView, Vulkan/XServer или других окон библиотека не делает.

## Android и совместимость

| Android | Сохранённый backend upstream |
| --- | --- |
| API 33+ | RuntimeShader / AGSL: настоящее преломление, blur, блики |
| API 31–32 | RenderEffect / GPU blur, приближённая линза |
| API 26–30 | Размываемый снимок GraphicsLayer, приближённая линза |

Для аппаратных backend нужна hardware acceleration. Групповое объединение
стекла работает с shader на API 33+; старые Android рисуют элементы отдельно.
На API 26–30 blur снимка выполняется на CPU, поэтому не обещается равная
производительность с API 33+. Скриншотов всего экрана и приватной reflection нет.

В 1.7.8 нет `UnplacedAwareModifierNode`. Убрана только оптимизация мгновенной
приостановки tone reader при unplace; public `onReset` и `onDetach` выполняют
очистку. Узел, оставшийся attached, но unplaced, может продолжать tone sampling
при перерисовке окна до reset/detach. Захват и все три renderer сохранены.

Проверка подготовки — статическое сравнение с upstream и публичными исходниками
Compose 1.7.8. Компиляция, unit tests и визуальная проверка ещё не выполнялись.

## Лицензии

Upstream — **Apache 2.0**, исходный текст сохранён в `LICENSE`.
Локальные правки совместимости также распространяются под Apache 2.0.
Источник, точный commit и полный перечень изменений — в `NOTICE`.

Самостоятельные копии находятся в штатном Android assets source set:

```text
src/main/assets/vitro/LICENSE  -> APK assets/vitro/LICENSE
src/main/assets/vitro/NOTICE   -> APK assets/vitro/NOTICE
```

Они входят в assets AAR, затем в mergeAssets приложения. Файлы корня модуля
не используются как build inputs для этой упаковки; дополнительных Gradle-задач
и расширения Kotlin/Java source dirs нет. При изменении LICENSE/NOTICE обновлять
и соответствующие asset-копии. Исходная Apache LICENSE и её asset-копия побайтово
совпадают с upstream; NOTICE и его asset-копия совпадают между собой.
Сборка, уже прошедшая mergeAssets до появления файлов, потребует следующего
запуска этой стадии. Наличие файлов в конкретном APK здесь не проверялось.

## Сохранённые локальные JUnit-тесты

В `src/test/kotlin` сохранены 7 upstream-классов и 35 методов `@Test`:

| Класс | Тестов | Проверяет |
| --- | ---: | --- |
| `GlassTest` | 5 | Калиброванные defaults, copy/builders, equality/hashCode, Identity |
| `GlassEffectStateTest` | 3 | Цвет текста по материалу и силе tint |
| `ValueClassesTest` | 2 | Значения и имена appearance / scroll-edge style |
| `GlassShadeTest` | 6 | Математику светлого/тёмного материала, dimming и tint |
| `BarsTest` | 5 | Поиск верхних/нижних баров и covered height |
| `BlurTapsTest` | 4 | Нормировку весов, предел taps и Gaussian reconstruction |
| `ToneTest` | 10 | Пороги яркости, weighted luminance, alpha/coverage и ByteBuffer stride |

Запуск из корня проекта в Windows PowerShell, с `JAVA_HOME`, указывающим на
JDK17, после завершения другого Gradle-процесса этого проекта:

```powershell
.\gradlew.bat :vitro:testDebugUnitTest --no-configuration-cache --console=plain
```

Это локальная JVM-задача с `junit:junit:4.13.2`; эмулятор не требуется.
Нужны настроенный Android SDK34 и доступные зависимости Gradle; задача сначала
компилирует main/test исходники модуля. Нативные библиотеки приложения и APK эта
задача не собирает. Отчёт при стандартном buildDir:
`vitro/build/reports/tests/testDebugUnitTest/index.html`.

Тесты проверяют вычисления, не реальный Android renderer: AGSL, GraphicsLayer
capture, PixelCopy, жизненный цикл Modifier.Node, поведение разных окон и
`isBackdropAvailable` существующими 35 тестами не покрыты. Robolectric и
instrumentation runner не подключены. Если возникает `Method ... not mocked`,
нужно исследовать конкретный Android-вызов; `returnDefaultValues = true`
намеренно не добавлен, чтобы не замаскировать ошибку. Запуск здесь не выполнялся.

Справка: https://developer.android.com/training/testing/local-tests
Совместимость JDK17 / Gradle8.10.2:
https://docs.gradle.org/8.10.2/userguide/compatibility.html
