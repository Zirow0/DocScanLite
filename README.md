# DocScan Lite

Кросплатформний додаток (Android + Linux Desktop для попереднього відлагодження) для швидкого сканування, обробки та локального зберігання документів.

## Особливості

- **Сканування документів** за 10 секунд
- **Редагування**: детекція границь, перспективне вирівнювання, фільтри (Авто, Ч/Б, Сірий, Сепія), яскравість/контраст, обрізка та поворот
- **100% локальне зберігання** — Room SQLite + DataStore на пристрої, без хмари
- **Linux Desktop + DevBench (`:desktopApp`)** — нативний Skia GUI для швидкого попереднього відлагодження перед перевіркою на реальному Android-пристрої

## Технології

- **Platforms**: Android 6.0+ (API 23+) та Linux Desktop (JVM 21 / Skia)
- **Architecture**: Clean Architecture + MVVM + Kotlin Multiplatform (KMP)
- **UI**: Compose Multiplatform + Material Design 3
- **Language**: Kotlin 2.0
- **DI**: Koin Multiplatform
- **Database**: Room KMP (Bundled SQLite) + DataStore Preferences Core
- **Camera**: CameraX (Android) / Virtual Camera + File Loader (Linux Desktop)
- **OCR**: ML Kit + Tesseract (Android) / Tesseract CLI + dev fallback (Linux Desktop)

## Структура модулів

```text
DocScanLite/
├── app/                    # Тонка Android-оболонка (MainActivity, FileProvider, CameraX manifest)
├── desktopApp/             # Linux Desktop GUI + DevBench + Headless Agent HTTP Bridge + E2E тести
├── shared-ui/              # Спільні Compose-екрани, ViewModels, Navigation, Koin DI (commonMain + android/desktop)
├── domain/                 # Бізнес-логіка, моделі та Use Cases (commonMain)
├── data/                   # Room KMP БД, DataStore, репозиторії (commonMain + android/desktop)
├── core/                   # PlatformBitmap, геометрія, сховище, AppLog (commonMain + android/desktop)
├── image-processing/       # Фільтри, гомографія/перспектива, детекція границь (commonMain)
├── ocr/                    # Платформний OCR (Android ML Kit/Tesseract + Linux CLI)
└── export/                 # Експорт зображень (Android + Linux)
```

## Початок роботи

### Вимоги

- JDK 21 (стандартний Gradle `jvmToolchain(21)`)
- Android SDK 36 (для збірки `:app`)
- Gradle 8.13+ (через `./gradlew`)

### Клонування репозиторію

```bash
git clone https://github.com/Zirow0/DocScanLite.git
```

### Робочий процес: Linux → реальний Android-пристрій

```bash
# 1. Ручне тестування у нативному Linux GUI + DevBench
./gradlew :desktopApp:run

# 2. Автоматичний E2E тест (Фото -> Обробка -> Збереження) + скріншоти
./gradlew :desktopApp:test

# 3. Headless HTTP Debug Bridge для LLM-відлагодження (127.0.0.1:9742)
./gradlew :desktopApp:runAgent

# 4. Фінальна збірка та встановлення на реальний Android-пристрій
./gradlew :app:installDebug
```

Детальніше про всі команди — у [BUILD_CLI.md](BUILD_CLI.md).

## 👥 Автори

- Майданович Михайло mmy-ds11-eds-25@lll.kpi.ua
- Данилович Анастасія danylovych.asya@lll.kpi.ua
