# Збірка та відлагодження проекту з командного рядка

Проект використовує **Kotlin Multiplatform + Compose Multiplatform** із двома цілями збірки:
1. **Linux Desktop (`:desktopApp`)** — нативний Skia GUI + панель DevBench + headless HTTP Debug Bridge для попередньої перевірки та відлагодження (вручну або через LLM-агента).
2. **Android (`:app`)** — повноцінний Android APK (CameraX, ML Kit / Tesseract) для фінальної перевірки на реальному пристрої.

## Передумови

- **JDK 21** (визначається автоматично через Gradle `jvmToolchain(21)`, хардкод шляху не потрібен)
- **Android SDK** (`ANDROID_HOME` або `local.properties`) — потрібен для Android-цілі `:app`
- *(Опціонально на Linux)* `tesseract-ocr` для реального локального OCR у `:desktopApp` (без нього працює dev-fallback)

---

## Етап 1: Попереднє відлагодження на Linux (`:desktopApp`)

### Інтерактивний Linux GUI + DevBench (ручне тестування)

Відкриває нативне вікно (412dp мобільний viewport + бічна панель DevBench із пресетами камери, вибором файлів, станом Room SQLite та живими логами):

```bash
./gradlew :desktopApp:run
```

### Headless Skia + LLM HTTP Debug Bridge (без X11/Wayland)

Запускає додаток у фоновому Skia-рендерері та відкриває локальний HTTP-міст на `http://127.0.0.1:9742`:

```bash
./gradlew :desktopApp:runAgent
```

Доступні ендпоінти:
- `GET /health` — статус рендерера
- `GET /ui/screenshot` (опційно `?out=/path/to/file.png`) — поточний кадр GUI у PNG
- `GET /ui/click?x=<px>&y=<px>` — натискання по координатах
- `GET /camera/preset?name=INVOICE_SKEWED|CONTRACT_SHADOW|SIMPLE_NOTE` — зміна синтетичної сцени камери
- `GET /camera/file?path=/abs/path/photo.jpg` — підміна фото з диска
- `GET /debug/state` — поточний маршрут, список документів у Room SQLite та останні логи `AppLog`

### Автоматичний E2E прогін на Linux (Фото → Обробка → Збереження)

```bash
./gradlew :desktopApp:test
```

Або повний скрипт перевірки (Linux E2E + Android Debug APK):

```bash
bash scripts/linux-gui-check.sh
```

Скріншоти кожного кроку зберігаються у `desktopApp/build/outputs/linux-gui-journey/`.

---

## Етап 2: Перевірка на реальному Android-пристрої (`:app`)

### Збірка Debug APK

```bash
./gradlew :app:assembleDebug
```

APK зберігається у `app/build/outputs/apk/debug/app-debug.apk`.

### Збірка та встановлення на підключений Android-пристрій

```bash
./gradlew :app:installDebug
```

Або через `adb`:

```bash
adb devices
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.docscanlite/.MainActivity
```

### Збірка Release APK

```bash
./gradlew :app:assembleRelease
```
