# x11-rust — контракт интеграции

Один сервер на процесс. Java-класс `com.winlator.cmod.xserver.rust.RustXServer` — единственный ABI.
Rust-крейт: `app/src/main/cpp/x11-rust/rust` (`libx11rust.so`), сборка через `app/src/main/cpp/x11-rust/CMakeLists.txt`.

## Разделение работы

| Зона | Кто | Файлы |
|---|---|---|
| Rust-сервер | агент A | `app/src/main/cpp/x11-rust/**` |
| Java-мост и миррор | агент B | `xserver/rust/**`, правки `XServer.java`, `Keyboard.java`, `WindowManager.java`, `WindowAttributes.java` |
| Настройка контейнера и UI | агент C | `Container.java`, `ContainerEditScreen.kt`, `strings.xml`, `XServerDisplayActivity.java`, `XServerComponent.java` |

Никто не редактирует файлы чужой зоны. Java-режим остаётся дефолтным и не должен меняться.

## Модель

Java-сервер **не удаляется**. В режиме `rust` он работает как миррор для рендера/UI:
рендер, FrameGen, эффекты, DirectScanout, task manager, frame rating не переписываются.

Rust владеет: сокетом, протоколом, состоянием окон/пиксмапов/GC, отрисовкой в CPU-буферы,
событиями, фокусом, вводом, Present/Sync/SHM/DRI3.

Java-миррор владеет: объектами `Window`/`Drawable` для существующего рендера,
`Pointer` (для CursorLocker/TouchpadView), метаданными для UI.

## ABI

См. `RustXServer.java`. Ключевое:

- `nativeCreate(w,h,depth)` → handle; `nativeStart(handle, path, listener)`; `nativeStop`; `nativeDestroy`.
- `nativeGetBuffer(handle, drawableId)` → прямой `ByteBuffer` (жив до `nativeDestroy`).
- `nativeCommand(handle, cmd, a,b,c,d,e)` — ввод и действия UI.
- Колбэки — на нативных потоках; Java-миррор синхронизирует сам.
- `onWindowContent(id)` вызывать **не чаще одного раза на окно за ~8 мс** (коалесить damage).
- `onWindowPresent(id, fd, ...)`: fd — socket с AHB (как в текущем DRI3); владение переходит Java.
- `onWindowCpu(id)` — окно снова рисуется CPU (сбросить GPU-текстуру).
- `getShmFd(shmid)` — Java вызывает `SysVSharedMemory.getFd`.
- Корень: `onWindowCreated(id, -1, 0,0,w,h, depth, true, false)` — `parentId == -1`.

## Java-API моста (фиксировано)

```java
// XServer.java
public interface RustInputBackend {
    void start(String socketPath);
    void stop();
    void pointerMove(int x, int y);
    void pointerMoveDelta(int dx, int dy);
    void pointerButton(int button, boolean pressed);
    void key(int keycode, int keysym, boolean pressed);
    void setRelativeMouse(boolean enabled);
    void destroyWindow(int windowId);
    void setFpsLimit(int fps);
    void bringToFront(int windowId);
}
public void setRustBackend(RustInputBackend backend);
public RustInputBackend getRustBackend();

// com.winlator.cmod.xserver.rust.RustXServerController implements XServer.RustInputBackend
public RustXServerController(XServer xServer);
```

## Инварианты

- Формат пикселей: X11 depth 24/32, `0x00RRGGBB`, little-endian → байты B,G,R,A.
  Рендер использует `VK_FORMAT_B8G8R8A8_UNORM` — совпадает, ничего не свапать.
- Строка = `width * 4` байта.
- Буферы не освобождать при ресайзе/удалении (Java может ещё читать): держать до `nativeDestroy`.
  `shortcut: старые буферы живут до destroy, апгрейд — refcount/generation.`
- Один epoll-поток на все соединения + отдельный pacer-поток Present. Никаких JNI-вызовов
  на каждый запрос: только колбэки состояния/кадра.
- Набор расширений как в Java: BigReq, MIT-SHM, DRI3, Present, Sync. XKB не делать.
- Ошибки протокола — X error, не паника. Паника в сервере = смерть приложения.

## Что портировать (эталон)

- `xconnector/*.java` + `cpp/winlator/xconnector_epoll.c` → `conn.rs`, `proto.rs`.
- `xserver/XClientRequestHandler.java`, `requests/*.java`, `Window*.java`, `Drawable.java`,
  `GraphicsContext*.java`, `Pixmap*.java`, `Keyboard*.java`, `Pointer.java`, `Cursor*.java`,
  `Atom*.java`, `Property.java`, `SelectionManager.java`, `GrabManager.java`, `InputDeviceManager.java`,
  `events/*.java` → соответствующие модули Rust.
- `extensions/*.java` → `ext/` (BigReq, MIT-SHM, DRI3, Present, Sync).
- `DesktopHelper.java` — фокус по клику/маппингу.

## Java-миррор (агент B)

- `RustXServerController implements XServer.RustInputBackend`.
- `WindowManager`: публичные `addMirrorWindow/removeMirrorWindow/notifyMirrorMap/...` —
  без отправки X-событий клиенту.
- `WindowAttributes`: сеттеры для миррора (`setOverrideRedirect`, `setCursor`).
- `XServer`: поле `RustInputBackend`, проверка в `injectPointer*`, `injectKey*`.
- `Keyboard.onKeyEvent`: при наличии backend транслировать и отдавать в Rust, Java-события не слать.
- Корень: `rootWindow.getContent().setData(nativeGetBuffer(h, rootId))`; `rootId` вернуть колбэком
  `onWindowCreated` с `parentId == 0` или отдельным первым окном.
- Метаданные: `WM_NAME`, `WM_CLASS`, `_NET_WM_PID`, `_NET_WM_HWND`, `WM_HINTS` (group) — из колбэка.
- `onWindowPresent`: `GPUImage(fd)` → `content.setTexture`, `setDirectScanout(true)`,
  затем `renderer.onUpdateWindowContent(window)`; fd закрыть после `GPUImage` (как DRI3Extension).
- `onWindowCpu`: `setTexture(null)`, `setDirectScanout(false)`, `notifyMirrorContent`.
- Курсор: `onCursorChanged` → `Cursor` + `Drawable` из `nativeGetBuffer(h, cursorId)`, повесить
  на `windowAttributes.setCursor` (и `CursorManager` для root).