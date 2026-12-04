# Границы модулей

## Фактические Gradle-модули · сверка 3 декабря 2026

Состав действует в 2.11.0-build175. Подтверждён `settings.gradle.kts` и зависимостями модулей.

| Модуль | Реализация | Допустимые прямые зависимости внутри проекта |
| --- | --- | --- |
| `:app` | Сборка реализации и контрактов, Activity, диагностика, подключение Android Auto | Все остальные модули из этой таблицы |
| `:core` | Модели, контракты, контроллеры каталога и Волны, разбор LRC | Нет |
| `:designsystem` | Скины, элементы управления, палитры, фокус и хранение оформления | `:localization` |
| `:feature:shell` | Маршруты и экраны плеера, медиатеки, поиска, радио и настроек. Показ текста песни | `:core`, `:designsystem`, `:localization` |
| `:feature:clips` | Видеоплеер, очередь и предварительная загрузка клипов | `:core`, `:designsystem`, `:localization`, `:provider:yandex` |
| `:library:local` | SAF, индекс SQLite, плейлисты, история, обложки, файловые операции и чтение локальных текстов | `:core` |
| `:library:offline` | Хранилище и синхронизация офлайн-кэша | `:core` |
| `:playback:android` | Media3, очередь, резерв Волны, системная медиасессия и сохранение позиции | `:core`, `:localization` |
| `:provider:yandex` | OAuth и адаптеры API Яндекса, включая тексты песен | `:core` |
| `:headunit:sidebar` | Плавающая панель и команды устройства | `:designsystem`, `:localization` |
| `:updater:android` | Манифесты обновления, загрузка и проверка APK, вызов установщика | Нет |
| `:localization` | Тексты приложения и выбор языка | Нет |

`:checkModuleDependencies` сверяет прямые зависимости между Gradle-модулями с правилами в корневом `build.gradle.kts`. Проверка входит в сборку GitHub Actions. Например, прямое подключение адаптера Яндекса или библиотеки файлов из `:feature:shell` даст ошибку с именами обоих модулей. Сторонние библиотеки и внутренние пакеты одного модуля проверка не анализирует.

Поиск Яндекса использует свою сессию запросов. Медиатека и локальный поиск обращаются к своим контрактам. `CatalogScreen` обслуживает демо и резервный просмотр локального индекса. Изменения этих входов описаны в [плане 2.10.1](PLAN_2_10_1.md#этап-3--каталог-и-системное-имя).

Совместимость старого системного MediaBrowser реализована в адаптере `:playback:android`. Сборочный переход в `buildSrc` передаёт обезличенные запросы чтения двух публичных источников в общий `BrowserSources`. Сессия и команды воспроизведения обслуживаются прежним адаптером. [D-011](PLAN_2_10_1.md#проверка-d-011).

[Исторические сверки](AUDIT_2026-10-02.md) и [аудит 2.5.0](AUDIT_2_5_RELEASE.md).

## Датированные изменения до 2.10.1

28 октября: [цикл2.6.4](PLAN_2_6_4.md). Core задаёт окно волны до10 и ограниченный
проход повторной выдачи; playback/android готовит все его полные аудиофайлы,
сохраняет предыдущий, отделяет будущую предзагрузку от истории прослушивания
и сохраняет явный Play. Shell/designsystem меняют представление источников,
фокус и широкую компоновку. Постоянный liked-кэш и обычные плейлисты не становятся
полными загрузками волны. [Реализация/проверки](MAINTENANCE_2_6_4_VERIFICATION.md).

19 октября2026: stable **2.6.3-build119** исправляет B-037 в core/WaveLoader
и provider/YandexWaveApi: последний пригодный recovery batch и возврат застрявшего
legacy к modern. OperationDiagnostic добавляет unavailable/seen/blocked и точный
cursorAdvanced. Границы модулей/очередь/история/дизлайки/предзагрузка сохраняются;
MainActivity, AudioService и TV notification не изменены. JVM145, API28 28/28,
API35 14/14 и signed startup API28/API35 прошли. Персональная приёмка отдельно;
119 опубликован по разрешению владельца; APK тот же, что прошёл проверки.
[Причина и доказательства](WAVE_RECOVERY_2026_10_19.md).

Сохранённый результат предыдущего **2.6.2-build117**. Android TV Open/Stop и возврат прежней
Activity/экрана сохранены. Исправлен startupAPI35 в creator options без изменения
проверенного API34 workaround. Владелец подтвердил запуск смартфона и разрешил
стабильный релиз; новую физическую приёмкуTV не объявлять.
TV notification/sessionActivity — playback/android; MainActivity/shell не
выбирают раздел по источнику. [Отчёт](STARTUP_2_6_2_VERIFICATION.md).

Дополнение8 октября2026: `buildSrc` — только сборочные Java/ASM-классы для
контролируемого ART-преобразования Media3; не отдельная runtime-служба.
AndroidPlayback/AndroidRadio отвечают за DISPLAY_* публичной системной сессии.
[Границы и сопровождение](ADR_043_PLATFORM_METADATA_COMPATIBILITY.md).

Исходная карта: 2026-09-09. Таблица задаёт логические границы, а не перечень
уже созданных Gradle-модулей; фактические этапы ниже обновляются по мере реализации.
Общую шину событий, «универсальный repository» и пустые модули не создаём.

| Модуль | Ответственность | Допустимые зависимости |
| --- | --- | --- |
| app | Composition root, маршруты, manifest, lifecycle entry points | UI и конкретные adapters только для сборки зависимостей |
| core:model/contracts | MediaId, ProfileId, playback/library contracts, errors | Kotlin; без Android/provider DTO |
| ui:designsystem | Tokens, reusable controls, input/focus policy | Compose; без сети/storage |
| feature:player | Player/mini-player/queue UiState и UI | Core contracts, design system |
| feature:library/search | Каталог, детали, поиск, фильтры/selection | Library/search contracts, design system |
| feature:profiles | Профиль, вход, переключение, session UiState | Profile/auth contracts, design system |
| playback | Queue engine, coordinator, checkpoint use cases | Core; backend/session/storage interfaces |
| library | Запросы каталога, indexing policy, playlist use cases | Core и storage/source interfaces |
| provider:yandex | API mapping, auth flow, wave protocol, capabilities | Core + network adapter; никакого UI |
| infrastructure:android | Media3/session, SAF, SQLite, settings, secrets, diagnostics | Core, соответствующие Android libraries |
| feature:clips | Видео UI и clip use cases | Core + clip provider/playback contracts |
| integration:headunit/sidebar | Overlay, команды устройства, optional capability | Android; публичные playback/settings contracts |
| distribution:update | Манифест/артефакт своего продукта, версия, проверка | Network, package identity, storage; без legacy feed |

## Физический старт для первого beta-прототипа

Достаточно `:app`, `:core` (чистые модели/контракты), `:designsystem`, `:feature:shell`
(экраны на mock data). Это начальная упаковка, а не объединение будущей бизнес-логики.
Экранные пакеты внутри shell разделены; реальные функциональные модули выделяются
при подключении поведения. Ни provider, ни Room, ни playback service пока не нужны.

DemoPlaybackController реализует минимальный UI-контракт, но явно является
демонстрационной моделью без звука. Не делать fake implementation production fallback.
При добавлении настоящего playback заменить привязку в composition root.

Эти четыре модуля созданы в M1. ShellModel получает Catalog и PlaybackController
из MainActivity; ядро не импортирует Android. Подробнее о границах сохранения
состояния и выбранных версиях — [BUILDING.md](BUILDING.md) и [ADR-002](DECISIONS/ADR-002-native-m1.md).

## Проверка границ

В M2 добавлены `:library:local` (SAF, чтение метаданных, атомарный JSON-индекс)
и `:playback:android` (Media3, MediaSessionService, постоянные checkpoints).
`PlayerApplication` связывает их с `ShellModel`. Service создаёт и освобождает
единственный ExoPlayer; UI получает Android-независимый PlaybackController.
Сканирование работает на Dispatchers.IO, аудиокоманды — на главном потоке.
Решение и пределы: [ADR-003](DECISIONS/ADR-003-local-playback.md).

В M3.1 внутри `:designsystem` выделен пакет `skin`: контракт `AppSkin`, данные
`PrismSkin`, каталог векторов `PrismIcons`. `:feature:shell` использует только
семантические роли `UiIcon`; каталог, профили и аудио не зависят от оформления.
Новые repeat/shuffle и операции очереди проходят через `PlaybackController`;
реальный адаптер делегирует перестановки/удаления самому Media3 без пересоздания
плеера. Сохраняются порядок, текущий трек, позиция и режимы каждого профиля.

M3.2: `UserCollections` и чистые изменения списков находятся в `:core`,
`LocalCollections` с AtomicFile — в `:library:local`, `CollectionsScreen` — в shell.
Хранилище не получает `PlaybackController` или `ContentResolver`; оно меняет только
собственный файл метаданных. Явный запуск списка проходит отдельной командой `playQueue`.

M3.3: `ArtworkCache` и `StorageMonitor` находятся в `:library:local`. Ядро передаёт
необязательный URI обложки, shell читает уменьшенное изображение вне UI-потока
и использует форму/запасную иллюстрацию скина. AndroidPlayback хранит логическую
очередь со ссылками на недоступные файлы отдельно от доступных MediaItem движка.
Фиксированная иерархия «Назад» и двойной выход относятся только к shell/Activity.
Решения: [ADR-007](DECISIONS/ADR-007-navigation-artwork-storage.md).

M4: `:provider:yandex` реализует device OAuth, проверку аккаунта и шифрованное
Android-хранилище. `AccountAuth` в ядре отделяет состояние экрана от credentials,
владеет отменой/поколениями операций и порядком записи сессий. Shell получает
только контроллер и безопасный `AccountAuthState`; не вызывает HTTP и не читает токены.
`PlayerApplication` собирает зависимости, `ShellModel` сообщает текущий профиль.
Клиентская конфигурация относится к сборке, пользовательские токены — к данным
каждого профиля на устройстве. [ADR-008](DECISIONS/ADR-008-profile-yandex-auth.md).

M4.1: OAuth записывается до необязательных сведений Музыки; `AccountSession.account`
может отсутствовать. Ядро управляет повтором опроса до истечения кода и обновлением
сведений из сохранённого токена. Транспорт классифицирует HTTP/сетевые сбои без
передачи сырых ответов в UI. Store читает схемы 1/2; [ADR-009](DECISIONS/ADR-009-auth-legacy-parity.md).

M5: `OnlineMusic` в core управляет страницами и поколением запросов. `YandexMusicApi`
и отдельный HTTPS-транспорт находятся в provider:yandex. Shell отображает модели,
передаёт команды и читает уменьшенные публичные обложки вне UI-потока. AndroidPlayback
объединяет выбранные онлайн-ссылки с локальной очередью; сервис использует Media3
ResolvingDataSource для запроса временного URL. Токены и временные ссылки не входят
в checkpoint/MediaItem. [ADR-010](DECISIONS/ADR-010-online-catalog-playback.md).

M6: `MusicTaste` и `MyWave` в core задают типизированные реакции и контракт
рекомендаций; отдельные `YandexTasteApi`/`YandexWaveApi` используют общий HTTP
адаптер провайдера. `ArtistRef`/`albumId` сохраняют идентичность объектов в
очереди. `AndroidPlayback` владеет жизненным циклом волны и рекомендационной
очередью; `TasteControls` только отображает состояние и передаёт команды.
В M6 офлайн-синхронизация ещё не была подключена; [границы и перенос](DECISIONS/ADR-011-wave-and-taste.md).

M6.2: `WaveRecovery` задаёт ограниченные повторы, `WaveAudioBuffer` внутри playback
готовит и проверяет полный следующий файл отдельно от текущего Media3 loader.
Провайдер отдаёт кандидатов целой порции, core выбирает один новый трек.
Временный буфер не является постоянной офлайн-коллекцией. В2.6.4 он расширен
до всего ограниченного окна: текущий/следующий первыми, один предыдущий сохраняется.
[Карта рабочих методов 1.x и правила продолжения](DECISIONS/ADR-012-wave-continuation.md).

M6.3: `OnlineMusic` управляет вложенными карточками и возвратом к каталогу,
`YandexMusicApi` получает popularTracks/direct-albums. Shell рассчитывает компоновку
по доступным границам, оставляя аудио и реакции в прежних модулях.
`app/EqualizerLauncher` открывает выбранный DSP или системную панель; playback
предоставляет только текущий audioSessionId. Иконка EQ входит в контракт скина.
[Решение](DECISIONS/ADR-013-fixed-player-and-artist-cards.md).

M6.4: `PlaybackState.supportsQueueOrdering` отделяет обычный список от волны;
`AndroidPlayback` разделяет остановку работы и завершение источника. Системный
player facade направляет режимы в контроллер, а не непосредственно в ExoPlayer.
[Правила Stop/Pause и отображения](DECISIONS/ADR-014-wave-source-and-queue-order.md).

M7.1 добавляет `core/OfflineMusic` — состояние, принадлежность профиль/аккаунт,
подтверждённые лайки, поколения работы и отмена. `YandexLikedMusicApi` получает
только track likes; новый `:library:offline` проверяет и атомарно сохраняет файлы.
`app/OfflineSyncService` обеспечивает фоновую ручную загрузку; shell использует
контракты, playback выбирает проверенный офлайн-файл до сети.
[Границы и источники алгоритмов](DECISIONS/ADR-015-liked-offline-sync.md).

M7.2: `AudioQualityPreferences` в ядре хранит независимые предпочтения потока
и кэша. `app/AudioQualitySettings` сохраняет ключи в preferences, shell отображает
выбор. Плеер и синхронизация передают снимок нужного качества в `OnlineMusicApi`;
`YandexMusicApi` выбирает вариант по проверенной формуле 1.x. Настройки не владеют
плеером или файлами. [Решение](DECISIONS/ADR-016-audio-quality.md).

M7.3: `core/CloudPlaylists` управляет облачными командами и состоянием диалога;
`CloudPlaylistApi` реализован в `YandexPlaylistApi`, `app` связывает аккаунты и
обновление OnlineMusic. Контроллер не получает плеер или офлайн-кэш; операции
не меняют проигрываемую очередь. [Решение](DECISIONS/ADR-017-cloud-playlists.md).

M7.4 расширяет тот же контракт снимком исходного списка и revision. Позиции
редактора сохраняют повторы и недоступные записи; они не берутся из очереди
воспроизведения. `YandexPlaylistApi` проверяет снимок перед записью и перечитывает
результат; shell предлагает название, подтверждение удаления и конечную позицию.
[Решение](DECISIONS/ADR-018-cloud-playlist-editor.md).

M8.1: `:playback:android` предоставляет `MediaLibraryService` с теми же двумя
источниками, что MediaBrowser 1.x. M8.2: Media3 `MediaButtonReceiver` возобновляет
остановленную службу; `AndroidPlayback` читает checkpoint текущего профиля для
системной карточки возобновления. Реальный CWG и boot остаются аппаратной
приёмкой. [Браузер](DECISIONS/ADR-019-system-browser.md),
[медиакнопки](DECISIONS/ADR-020-media-button-resumption.md).

M8.3: `app/DiagnosticsJournal` хранит только ограниченный список кодов событий
в приватном файле и экспортирует снимок через MediaStore. `feature:shell`
получает интерфейс `DiagnosticsAccess` и показывает журнал в настройках,
не импортируя хранилище или аккаунты. Аудиосервис сообщает приложению только
свои фиксированные события через `PlaybackHost`. [Решение](DECISIONS/ADR-021-diagnostics.md).

M12.1: `:updater:android` читает только манифест и APK 2.x по HTTPS, проверяет
размер, SHA-256, пакет, Build и подпись, затем передаёт локальный файл
системному установщику через FileProvider. `app/UpdateCoordinator` хранит
суточный интервал автопроверки и ожидающую установку. `feature:shell` получает
только `UpdateAccess` и не знает сетевых адресов или Android PackageManager.
[Решение](DECISIONS/ADR-027-independent-updater.md).

- Core собирается/тестируется без Android runtime.
- UI не импортирует YandexMusicClient, DAO или implementation другого feature.
- Протоколы и backend проверяются отдельно от экранов; сборка приложения
  подтверждает подключение адаптеров, а не работоспособность внешнего API.
- RepoWise использовать для проверки связей после выделения модулей; зависимости
  подтверждать Gradle-конфигурацией и исходниками.


### Эфирное Радио2.5

Без новых пустых Gradle-модулей: контракты/RadioController в `core`,
YandexRadioApi в `provider:yandex`, AndroidRadio/общий AudioService в
`playback:android`, экран в `feature:shell`, композиция в `app`.
Общая авторизация и отдельная серверная коллекция станций; эфир не является
трековой очередью или офлайн-кэшем. [Границы и причины](ADR_042_FM_RADIO_SHARED_OUTPUT.md).

### Восстановление сеанса beta92

Без новых Gradle-модулей: LaunchStateStore в `playback:android`,
ClipCheckpointStore в `feature:clips`, координатор явного запуска и preferences
навигации в `app`. Music/Radio сохраняют своё состояние в существующих адаптерах;
RadioController в `core` принимает callbacks чтения/записи навигации профиля.
[Поведение, проверка lifecycle и границы](SESSION_RECOVERY_2_5_VERIFICATION.md).

Beta93: `RadioController` разделяет ошибки справочников и details generation,
передаёт cursor и различает новую выборку/append; `YandexRadioApi` читает
cardInfo.description как текст; `RadioScreen` хранит list/grid state за Dialog
и возвращает FocusRequester. [Проверки](RADIO_CATALOG_2_5_VERIFICATION.md).

### Возврат из внешнего видеоплеера beta94

`feature:shell` сохраняет текущий Compose-раздел при openClips. `app` отделяет
persisted route=clips (восстановление активного видео) от clips_return_route
(экран за Activity). MainActivity получает shellRoute, ClipActivity вызывает
enterClips/leaveClips; повторная Activity не затирает сохранённый раздел.
Finish сохраняет паузу и возвращает раздел. Новые модули и аудиоалгоритмы не нужны.
RadioScreen использует автоматические carousel/grid triggers; ручные More удалены,
при issue доступны retryMore/refresh. [Проверки](CLIP_BACK_2_5_VERIFICATION.md).

### Проверка интернета beta95

Core InternetConnection/InternetCheck: наблюдаемый порт и отдельный5-секундный
grace на экран. App AndroidInternetConnection: default network callbacks,
VALIDATED и краткий HEAD fallback без OAuth при отсутствии системной проверки.
Shell InternetNotice не включается в local/offline; OnlineMusic.reconnect
заменяет запрос старой сети, без изменения запроса/профиля. ClipControls использует
общий статус; ClipActivity ждёт первое подключение только в STARTED, recovery
читает checkpoint своего профиля. [Проверки](INTERNET_2_5_VERIFICATION.md).

### Аудит stable97

LocalCatalogIndex schema4 сохраняет ID/added_at и снимает metadata-cache только
с кандидатов прежних заполнителей. SafLibrary хранит отсутствующие теги пустыми;
LocalTagLabels переводит подписи без изменения реальных имён. RadioController
останавливает страницы без прироста уникальных станций; OnlineMusicController
возобновляет отменённый незагруженный родительский запрос. ShellApp использует
delegated derivedStateOf для актуального route до следующего кадра.
MessageScreen удалён; FallbackArtwork нужен без обложки. DemoCatalog/контроллер
остаются тестовыми зависимостями и удаляются R8 из release.
[Проверки и ограничения](AUDIT_2_5_RELEASE.md).
