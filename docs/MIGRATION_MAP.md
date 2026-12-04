# Карта переноса и модулей

В 2.11.0 модели текста и разбор LRC находятся в `core`. Яндекс получает текст через `provider/yandex`, файлы устройства и USB читаются через `library/local`. Источник текста выбирается при сборке приложения. Экран плеера управляет показом и прокруткой по позиции воспроизведения. Системные клиенты по-прежнему получают метаданные и обложку трека через медиасессию. [Тексты песен](PLAN_2_11_0.md#тексты-песен).

[Ревизия Build 164](AUDIT_BUILD164_2026_12_02.md#где-работают-границы-модулей) фиксирует действующий граф Gradle. Ближайшие границы для доработки — подготовка команды воспроизведения, поставщики автомобильного каталога и контракт клипов с провайдером. За каждым переносом должна стоять проверка поведения через существующие входы.

В цикле 2.10.1 ответственность за актуальность подготовленного автомобильного пункта осталась в медиасессии `:playback:android`. Правило догрузки станций перенесено в общий `:core`; экран радио, медиакнопки и дерево Android Auto используют один код. [План и проверки](PLAN_2_10_1.md).

Радиокаталог выбирает список из текущей вкладки, карусели коллекции или поискового запроса. AndroidRadio применяет его для станционных медиакоманд и отдельно хранит регион текущего эфира. [Проверки](PLAN_2_10_1.md#медиакнопки-и-активный-список-радио).

Автомобильный каталог передаёт выбранные треки и два потока соседних страниц. Порядок, позицию, переходы и отмену загрузки при смене источника обслуживает плеер. Поисковый экран и телефонная коллекция сохраняют собственное состояние. [Этап B-061](PLAN_2_10_1.md#этап-2--b-061).

Лайк, дизлайк и меню локального файла используют `UserCollections`. Состояние отметки хранится в существующем локальном списке профиля, а модуль воспроизведения продолжает управлять очередью. [Локальное избранное](PLAN_2_10_1.md#локальное-избранное).

В плеере наличие «Локального избранного» определяется содержимым коллекции профиля. История воспроизведения сохраняет позицию избранного отдельно от пяти мест обычных списков. [Меню плеера](PLAN_2_10_1.md#локальное-избранное-в-меню-плеера).

Прежняя связь `CatalogScreen` с Яндексом и поиском удалена. Рабочие экраны обращаются к контрактам источников. Граф прямых Gradle-зависимостей проверяется по зафиксированным границам. [Границы модулей](MODULES.md).

Старый платформенный MediaBrowser получает общедоступный список из `BrowserSources`, даже если Android до API 28 убирает из запроса данные о клиенте. Команды и автомобильное дерево по-прежнему обслуживает медиасессия. [D-011](PLAN_2_10_1.md#проверка-d-011).

В 2.10.0 массовый выбор в медиатеке Яндекса использует пагинацию коллекции и собственную нижнюю панель. Поисковый экран сохраняет свои действия.

В 2.10.0 раздел «Поиск» использует локальный индекс для устройства/USB и отдельную сессию запросов для Яндекса. Онлайн-поиск и коллекция делят метаданные с плеером.

В 2.10.0 Android Auto использует собственный каталог и поиск через AudioService поверх очередей активного профиля. Клипы запускаются как аудио через ClipWaveController. [Android Auto](ANDROID_AUTO_2_10_0.md).

В медиатеке 2.9.1 интерфейс папок и редактор находятся в `feature/shell`. Идентичность файлов, порядок треков и групповые правки определены в `core`. Обход дерева, операции с носителями, индекс SQLite и сохранение ссылок принадлежат `library/local`. Раздел Яндекса использует существующий онлайн-каталог. Папка передаёт плееру устойчивый идентификатор, плейлист — ID из коллекции. Движок сохраняет очереди и позиции для пяти мест профиля и последнего прослушанного списка. Интерфейс вызывает `PlaybackController.resumeLocalList` для возврата. [Сценарии](LIBRARY_2_9_1_VERIFICATION.md).

Для радиостанций `core/RadioLineup` хранит порядок исходного списка, его тип, индекс и курсор следующей страницы. `AndroidRadio` запоминает список по профилю. Команды медиасессии и стрелки панели вызывают один обработчик переключения эфира. [Поведение](LIBRARY_2_9_1_VERIFICATION.md#переключение-станций).

19 ноября опубликован [2.9.0-build151](RELEASE_2_9_0_VERIFICATION.md).
Online-контракт передаёт порядок смешанной выдачи, страницы и ключи волн.
Яндекс-адаптер читает их из mixed search, shell запускает результат через
существующее воспроизведение волны. OfflineSyncService удерживает CPU на время
активной синхронизации. Ожидание и повтор временного сетевого сбоя выполняются
в офлайн-координаторе. [Поиск](SEARCH_TOP_2_9_0_VERIFICATION.md) · [B-055](BUG_REPORT.md#b-055--синхронизация-офлайн-кэша-прерывается-при-сне-планшета).

В 2.9.1 `library/offline` записывает ID3 `APIC` для кэша и экспорта и отдаёт
изображение из MP3 через приватный `ContentProvider`. Прежние имена, паспорт,
разделение профилей и обычная докачка сохранены. `app` предлагает разрешённые
деревья SAF, `library/local` переиспользует разрешение на чтение.
[Границы и проверки](MP3_ARTWORK_AND_FOLDER_ACCESS_2_9_1_VERIFICATION.md).

18 ноября, стабильный [2.8.3-build150](RELEASE_2_8_3_VERIFICATION.md): core/WaveTrack получает необязательный sessionId;
provider/yandex сериализует session/station JSON feedback по контексту элемента.
playback/android хранит контекст каждого трека и читает прежний общий waveSession,
переносит только незавершённый foreground Play через detach/attach и фиксирует
явный пустой OFFLINE. Проверка нового списка использует его источник, а connected
отражает жизнь движка независимо от очереди. Явный Вкл хранит отдельный запрос
до готовности метаданных, с profile/revision fence и отменой новой Pause.
Из offline удалён один internal-метод
без вызовов. Все12 модулей и направления зависимостей сохранены;
[карта и доказательства](AUDIT_2_8_3_VERIFICATION.md).

17 ноября2026 опубликован **2.8.2-build148** тем же APK без изменений продукта.
[Полный состав](RELEASE_2_8_2_NOTES.md), [доставка](RELEASE_2_8_2_VERIFICATION.md).


17 ноября,148: ClipControlsView слушает системный touch mode, хранит ожидающий
переход к навигации пульта и выбирает Play независимо от предварительного фокуса
Android6. Подписка ограничена attach/detach; touch-focusable по-прежнему false.
Контроллер воспроизведения/источник/намерение/диагностика не менялись.
[Причина/проверки D-010](CLIP_FOCUS_2_8_2_VERIFICATION.md).


17 ноября,2.8.2: core/PlaybackStartMode хранит персональную политику и считает
настоящие входы в UI. App/PlaybackStartSettings сохраняет её по profileId;
PlayerApplication применяет режим к восстановлению музыки/радио, MainActivity
и ClipActivity сообщают о входе/выходе. AndroidPlayback использует прежний
отменяемый resumeOnLaunch, без пересоздания очереди. Clips учитывает режим
первого старта/возврата. Shell показывает настройку в профиле; все8 переводов.
Старые SESSION_MEDIA_BUTTON/SESSION_COMMAND и снимок флагов146 сохранены,
добавлены STARTUP_AUTO/OFF/ON. Новых разрешений, модулей или формата кэша нет.
[План и границы](PLAN_2_8_2.md). Ниже — исторические этапы до этого поручения.

17 ноября: [AGAMA6.1.3/источник Pause перед сном/контроль PID](FORUM_FOX7_AGAMA_613_2026_11_17.md).
Функции, модули и политика Play/Pause не менялись. Входящую Pause создаёт
собственный режим сна AGAMA; D-004 у пользователя остаётся открыт.

15 ноября2026, ручной146: core/OperationDiagnostic хранит типизированные
keyCode/action/repeat/time и playWhenReady/isPlaying/suppression; AudioService
наблюдает onMediaButtonEvent до штатной Media3-обработки и возвращает false.
AndroidPlayback добавляет одинаковый снимок флагов к исходной кнопке и итоговому
SESSION_COMMAND. Данные, разрешения, настройки и политика проигрывания не меняются.
[Проверки/доставка](MEDIA_BUTTON_DIAGNOSTICS_2_8_1.md).

15 ноября2026 **2.8.1-build145 опубликован** по разрешению владельца, без
пересборки. Код переносимых кэшей и разделения настроек не менялся при публикации.
[Доставка и форум](RELEASE_2_8_1_VERIFICATION.md).


14–15 ноября, 2.8.1: core/OfflineMusic предоставляет lease файловой операции
и подтверждённые ключи лайков. library/offline/CacheDirectories хранит частные
привязки владельцев и переносимый паспорт, мигрирует известные v1-корни,
проверяет и журналирует перенос/подключение. CacheLocationController защищает
owner/enabled; LikedFileStore сохраняет индекс/IO-locks и чистит приватный кэш
удаляемого профиля. FileTransferService проверяет ожидаемого владельца результата
SAF. Shell разделяет общие и персональные настройки; музыкальные папки остаются
общими. Движок воспроизведения/буфер волны и MP3-кодек не переписывались.
Новых модулей/разрешений нет. [Отчёт](OFFLINE_CACHE_2_8_1_VERIFICATION.md).

14 ноября 2026 **2.8.0-build144 принят и опубликован** без пересборки. Профили
людей, продолжение контекстной функции и B-050 завершены; код/границы модулей
не менялись при публикации. [Доставка/форум](RELEASE_2_8_0_VERIFICATION.md).


14 ноября,144: AndroidPlayback.playMyWave возобновляет активную волну вместо
перезапуска, WaveAudioBuffer.clear ограничен текущим profileId. Новый модуль,
параметр UI или разрешение не добавлены; [B-050/проверки](LOCAL_PROFILE_WAVE_RETURN_2_8_0.md).


14 ноября,143: core защищает local и хранит имя/готовность подключения;
library/local мигрирует schema1/2→3, сохраняет ID и данные, убирает приоритет
старых ручных подписей. App восстанавливает имена из Keystore. Shell хранит
исходное действие в SavedStateHandle, дожидается аккаунта и выполняет его один раз.
Отмена удаляет незавершённое подключение; обычная смена профиля на паузе.
Новых модулей/разрешений/алгоритмов видео и политики автозапуска нет.
[Исходники и проверки143](ACCOUNT_ACTION_CONTINUATION_2_8_0.md).

14 ноября: [упорядочена подготовка GitHub Releases](RELEASE_ORDER_AUDIT_2026_11_14.md) —
один Draft140 с тем же APK, старый отозванный Draft122 убран с сохранением тега
и резервной копии. Код/границы модулей/версия APK не менялись; Latest137.

14 ноября: в140 добавлен контекст media-команд в core/OperationDiagnostic и
playback/AudioService, снимок прежнего intent в AndroidPlayback, lifecycle
в MainActivity. Политика управления сохранена; новых модулей/разрешений нет.
[Проверки, ограничения Android и APK140](SESSION_COMMAND_DIAGNOSTICS_2_8_0.md).

13 ноября, после139: возобновлён D-004, [свежий лог137/№111](FORUM_FOX7_FRESH_137_2026_11_13.md).
Успешное восстановление, затем PAUSE/CONTROLLER с неизвестным источником;
это анализ действующего AudioService/AndroidPlayback, без переноса алгоритмов,
нового модуля или изменения политики запуска.1003 из старого126 не повторился.

13 ноября, начат [цикл2.8.0/пользовательские профили](PLAN_2_8_0.md): core/UserProfiles
хранит стабильные ID, library/local мигрирует список в AtomicFile без переноса
аккаунтов/очередей на другие ключи. AccountAuth принимает динамический список,
SafLibrary сохраняет общий каталог. Язык/тема/масштаб и выбранный скин получают
персональные ключи; старые общие значения служат миграционными значениями.
Переключение сохраняет прежний контракт Pause; новых модулей не создаётся.
В138 пройдены JVM175+4 app/4 buildSrc, по65 native23/35 и16 TV28; в139 —
повтор по5 UI23/35/TV28, signed upgrade и release UI на23/35.
[Профильные проверки138/139 и актуальный140](USER_PROFILES_2_8_0_VERIFICATION.md).
Владельческая приёмка и публикация ещё предстоят; stable137 не меняется.

13 ноября,137/B-048: AndroidPlayback сохраняет тот же bounded JSON отдельно
в myWaveState:profile:account; смена источника оставляет готовые WaveAudioBuffer
файлы и отменяет только незаконченные задачи. Возврат через playMyWave сверяет
аккаунт/request и использует существующий finishReferenceRestore. Stop/новые
настройки остаются сбросом. Новых модулей/сервисов/переводов не требуется.
[Native red/green и ограничения](WAVE_SOURCE_RETURN_2_7_0_VERIFICATION.md).

13 ноября, завершённый [цикл2.7.0/Android6+](PLAN_2_7_0.md): все11 Android-модулей
продукта min23, Java/NIO desugaring, совместимые язык/сеть/службы/updater/
MediaExtractor/обложки. Core сохраняет чистый JVM и получает standalone lint;
ExportFileName обходится без String.codePoints. LegacyTls на23 и штатный
Network Security Config на24+ добавляют официальные ISRG CA. Границы модулей, пакет/ключ/профили и
исправление Stop133 сохранены. [Реальные результаты и остаток](ANDROID6_2_7_0_VERIFICATION.md).
Опубликован Stable137/min23,4PDA№109 и шапка с группами9+/10+; новых продуктовых
модулей и OEM-функций нет. [Проверка доставки](RELEASE_2_7_0_VERIFICATION.md).

12 ноября после выпуска132 B-047 открыт повторно. Лог и штатный deleteIntent
выявили сброс окна через sessionStop. AndroidPlayback теперь сохраняет сеанс
при обычном Player.stop, AudioService и TvMediaNotificationProvider направляют
явную TV-кнопку в отдельный сброс. OperationDiagnostic различает эти причины.
Новых модулей/разрешений нет; stable132 сохраняется. [Разбор и проверки](WAVE_NOTIFICATION_STOP_2_6_6_VERIFICATION.md).

12 ноября: [исправления WA-01…WA-10 в132](WAVE_SOURCE_FIXES_2_6_6_VERIFICATION.md).
AndroidPlayback согласует touch/controller и готовый непрерывный участок Media3;
Wave checkpoint восстанавливается без local scan и сохраняет конец server cursor.
Core MusicTaste отделяет локальные реакции от фонового state; AccountAuth ERROR
при истечении входа не считается logout. Необязательный waveAccount читается
совместимо со старыми snapshot, доступ к аудио по-прежнему account-scoped.
Новых модулей нет. Подписанный132 проверен на API28/API35 и принят владельцем.
[Обычный выпуск и update feeds132](RELEASE_2_6_6_VERIFICATION.md) опубликованы
без повторной сборки; исходники продукта остались be1fb3b.

## Исторические срезы до публикации132

11 ноября:129 не принят после повторной потери середины трека. Исправлены
автоматический переход после Pause/тихой ошибки и сохранение всего подготовленного
окна между запусками. AndroidPlayback разделяет автоматический и ручной Next;
WaveAudioBuffer сохраняет полные файлы и account-scoped индекс. Явный Stop
очищает окно, применение настроек немедленно запускает новую волну. Stable125 сохранён.
[Текущий разбор и проверки](WAVE_PAUSED_QUEUE_2_6_6_VERIFICATION.md).
[Подписанный131 опубликован](MANUAL_2_6_6_BUILD131.md):55 native на каждом API,
CI/подписанные upgrades/публичные хэши прошли; физическая приёмка ещё не получена.

10 ноября, подписанный129 после отрицательного отзыва127: AndroidPlayback больше
не выводит сохраняемый Play/Pause/Stop из технического состояния при checkpoint.
AudioService отделяет служебную Pause onTaskRemoved от команды пользователя;
пустой движок не обнуляет выбор/позицию, ERROR аккаунта не удаляет волну.
Core расширен типизированными SessionIntent/SessionStateReason для диагностики;
новых модулей и UI-настроек нет. [Текущие проверки](WAVE_IDLE_RESTORE_2_6_6_VERIFICATION.md).
PlayerApplication при foreground условно завершает незавершённое сохранённое
намерение в живом сервисе, с проверкой ревизии после очереди focus/noisy callbacks.

10 ноября, кандидат127: PlayerApplication восстанавливает также Pause;
AndroidPlayback сохраняет запрошенный Play при обновлении метаданных, готовит
Pause без Play и использует актуальную доступность reference. LaunchStateStore
добавляет per-profile stopped с консервативной миграцией старого false/позиции.
Новых модулей/экрана/настройки Плей / Авто / Пауза нет. [Проверки](WAVE_SESSION_RESTORE_2_6_6_VERIFICATION.md).

10 ноября: [чтение Fox_7 №103 и сверка MainActivity/PlayerApplication/AndroidPlayback](FORUM_FOX7_STARTUP_REVIEW_2026_11_10.md).
Сетевое исправление126 не принято как устранение личного D-004. Новый код/модули
не добавлялись; отличие нового запуска от возврата в живой процесс требует отдельной проверки.

5 ноября, локальный126: PlayerApplication передаёт ревизию launch-команды и
доступность сети в AndroidPlayback. Адаптер ограниченно завершает ожидающий
музыкальный Play после NETWORK/SERVER; генерация отсекает старую команду до
checkpoint. Core расширен только типизированными диагностическими кодами.
Новых модулей нет; отдельные радио/клипы и boot не перерабатывались.
[Цикл2.6.6 и доказательства](STARTUP_RECOVERY_2_6_6_VERIFICATION.md), stable125 сохранён.
8 ноября: тот же126 [размещён для ручной проверки](MANUAL_2_6_6_BUILD126.md),
код, APK, Build и update feeds не менялись.

5 ноября: [цикл2.6.5](PLAN_2_6_5.md) отделяет в core/OfflineStore быстрый planSync
и syncIncremental от прежних строгих sync/load. library/offline строит план по
свежему inventory/метаданным и маркерам завершения; известное повреждение хранится
отдельно от ожидаемой SHA. OfflineMusic сначала скачивает недостающее аудио.
Shell читает file/content-обложки с ограничением декодирования и ревизией картинки.
MainActivity/OfflineSyncService передают выбор полной проверки; отмена/foreground
не заменяются отдельной службой. Добавлены8 переводов; новые модули не создавались.
Реализация проверена: JVM162+4, native42 API28/7 API35, lint0/82 и CI success.
Подписанный125 проверен upgrade/startup на API28/35, принят владельцем и
выпущен как **2.6.5-build125** без пересборки. [Публикация](RELEASE_2_6_5_VERIFICATION.md).

30 октября 2026: [шесть целей2.6.4](PLAN_2_6_4.md) и B-039/B-040/B-041/B-042/B-043
вошли в stable **2.6.4-build124**. Core задаёт ограниченную волну и indexed lookup кэша;
playback/android готовит полные временные файлы, сохраняет Play и отдельный
офлайн-сеанс profile+account. library/offline хранит ограниченные proof целостности
с инвалидацией и не держит общий lock во время полного чтения другого файла.
Холодный catalog использует bulk StorageNode inventory и app-private owner/location/
schema-индекс: свежие атрибуты читаются всегда, JSON — только при изменении/неизвестности.
Core хранит отменяемый loadJob, playback/UI — pendingSource отдельно от origin/очереди.
Постороннее сканирование местной музыки не блокирует явный Offline.
ClipControlsView исправляет native touch/DPAD; decoder/API клипов не менялись.
Shell/designsystem сохраняют три источника, подпись, фокус и перестановку широких блоков.
Восемь пакетов локализации уточняют качество. Новых модулей заранее не создавали.
Офлайн-сеанс не заменяет будущую явную команду сохранения произвольного локального списка.
[Актуальные доказательства](OFFLINE_COLD_2_6_4_VERIFICATION.md); отчёт122 остаётся историческим.
tools/Create-DistributionTag.py, Prepare-UpdateManifest.ps1 и Refresh-UpdateMirrors.ps1
сохраняют B-043: compact immutable apk-ref, проверка полного дерева/байтов/полных feeds.
Опубликованный123 остаётся в истории; его warm-результаты не подменяют cold-проверки.

Уточнение28 октября: исправления текущего воспроизведения/фокуса и компоновки
отделены от новых возможностей в [плане этапов](ROADMAP.md#порядок-следующих-этапов).
Новый источник автоматического переключения, хранение отдельной локальной сессии
и расширенные аккаунты относятся ко второму этапу; новые модули не создавались.

28 октября: [аудит форума](FORUM_PLAN_AUDIT_2026_10_28.md) дополнил планы
online/offline-переходом и подготовкой следующих треков волны, уточнил профили
и локальное возобновление. Это требования/наблюдения, новые модули и изменения
runtime этим аудитом не создавались; исправления предшествуют новым функциям.

22 октября: [планы будущих версий](ROADMAP.md#будущие-версии) включают текст песни,
переключение станций, локальный список, планшетную компоновку и улучшение профилей.
Реализация и новые границы модулей этим документальным обновлением не заданы.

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

**2.6.1-build107**: core WaveLoader/WaveHistory/PlaybackState/MusicTaste/OfflineMusic/
OperationDiagnostic; provider YandexWaveApi/AndroidTasteStore/HTTP transports;
AndroidPlayback/MediaSession; LikedFileStore/AudioExporter/Mp3AudioWriter;
shell кнопки и выбор битрейта. Курсор station сверён с getMoreMyWave/getMyWaveLegacy
1.x, исходники 1.x не менялись. Cache v1, package и подпись сохранены.
[Проверки и границы](PATCH_2_6_1_VERIFICATION.md).

**2.6.0-build106**: core/FileTransfers, library/offline StorageNode/CacheDirectories/
AudioExporter/Mp3AudioWriter; app FileTransferService/SAF pickers; shell окна
и действия экспорта. Формат cache v1 и independent package/signing сохраняются.
[ADR-044](ADR_044_CACHE_LOCATION_AND_MP3_EXPORT.md), [проверки](FILE_TRANSFERS_2_6_VERIFICATION.md).

2.5.5-build104: InterfaceScalePreferences/InterfaceScale/PlayerViewportFit
в designsystem; InterfaceScaleScreen и маршрут interface_scale в shell.
MainActivity меняет Compose density и Configuration совместно; ClipActivity
создаёт scaled context только для ClipControlsView. Playback/core/API/SideBar
не изменялись. [Проверки](INTERFACE_SCALE_2_5_5_VERIFICATION.md).

Исторический патч2.5.4-build102: ClipVideoView явно удерживает экран по событиям ExoPlayer.
YandexMusicApi/PlaylistApi/TasteApi/LikedMusicApi допускают непрозрачный track ID;
account/artist/album/playlist остаются числовыми. LikedFileStore хранит UGC
под прежними hash-именами; оба аудиовалидатора используют sampleTrackIndex,
а не знак PTS. parseTrack/getDirectUrl1.x сверены;1.x не менялся.
[Причины и проверки](PATCH_2_5_4_VERIFICATION.md).

Предыдущий патч2.5.3-build101: ThemePreferences в designsystem, загрузка/сохранение в MainActivity,
ShellApp получает режим снаружи. SafLibrary поддерживает read-only file roots
наравне с SAF; MountedFolderPicker только выбирает папку API28/29.
WaveHistory в core сохраняет ключи вне короткой очереди AndroidPlayback;
YandexWaveApi остаётся адаптером протокола1.x. [Подробный отчёт](PATCH_2_5_3_VERIFICATION.md).

Системные DISPLAY_*/ART из99 сохранены без дополнительной доработки.
Сам ручной APK99 не изменён; D-003 отложен. [ADR-043](ADR_043_PLATFORM_METADATA_COMPATIBILITY.md).

Стабильный срез: **2.5.5-build104** / API28. Настройки/источники волн и режимы
из beta81/82 включены в stable; [контрольный отчёт](RELEASE_2_4_0_VERIFICATION.md).
Patch84 ограничивает кнопку/окно настроек активной My Wave; [проверки](PATCH_2_4_1_VERIFICATION.md).

Патч2.5.1 сверяет быстрый старт с YmpPlaybackService/YmpRepository1.x:
первый трек сразу, следующий в фоне. Устранено ожидание общего Mutex полной
проверки постоянного кэша. OfflineMusic использует быстрый catalog, проверка
выбранного файла остаётся в LikedFileStore.audio. ClipActivity отделяет явный
вход с Play от восстановления Pause; VideoSize применяется при первом кадре.
[Отчёт](PATCH_2_5_1_VERIFICATION.md). Репозиторий1.x не изменялся.
Путь данных/модули сохраняются; адаптации API28 не изменяют алгоритмы API29+.
Stable2.5.0-build97 (раздел реализован в87): отдельный раздел FM Радио по выбранному варианту1,
через `core/RadioController`, `provider:yandex/YandexRadioApi`,
`playback:android/AndroidRadio` и `feature:shell/RadioScreen`. Это новый FM API,
не копия трековой очереди/rotor1.x. Авторизация использует прежний AccountAuth;
эфир использует общий AudioService. [ADR-042](ADR_042_FM_RADIO_SHARED_OUTPUT.md),
[проверки](RADIO_2_5_VERIFICATION.md). Реальная запись коллекции требует приёмки.
В beta92 LaunchStateStore (`playback:android`) хранит последний выход и play intent,
ClipCheckpointStore (`feature:clips`) — текущий клип и позицию. `app` координирует
foreground-восстановление и хранит навигацию; RadioController сохраняет вкладку/
поиск/фильтр по профилю. Существующий музыкальный checkpoint переиспользован.
Старые строки о восстановлении на паузе относятся к указанным историческим build;
новое требование владельца продолжает ранее играющий источник при открытии.
[Результат и границы](SESSION_RECOVERY_2_5_VERIFICATION.md).
В beta93 core исправляет конкурентные ответы справочников и cursor новой
выборки, provider читает описание станции как простой текст, shell показывает
сетки/карусели и модальную карточку с сохранением места/фокуса. Аудиоадаптер
не менялся. [Проверки](RADIO_CATALOG_2_5_VERIFICATION.md).
Stable97: LocalCatalogIndex schema4 сохраняет ID/added_at и перечитывает
только кандидатов прежних заполнителей; реальные имена не заменяются.
Shell LocalTagLabels переводит отсутствующие поля. Core Radio/OnlineMusic
исправляют B-015/B-016. Старый MessageScreen клипов удалён; дизайн-подложка
осталась как FallbackArtwork. [Аудит](AUDIT_2_5_RELEASE.md).
Таблица фиксирует происхождение и проверку алгоритмов. Номер старого build
в строке — момент переноса, а не текущая версия приложения.
Fxx: [карта функций](FEATURE_INVENTORY.md); Sxx: [reference1.x](LEGACY_1X_ANALYSIS.md).

Позднейшие изменения: все три сценария F17 завершены в75–77,
диагностика F23 дополнена в78, навигация F19 исправлена в79.
[Последнее исправление](PATCH_2_3_4_VERIFICATION.md), [план2.3](PLAN_2_3.md).
Подробные фактические границы модулей: [MODULES](MODULES.md).
Для F20/F26 есть отдельное подтверждение самого CWG3.6.3-R2/API29 на
эмуляторе: логотип, эфирные метаданные и Pause/Play в signed87;
[CWG-проверка](RADIO_CWG_VERIFICATION.md). Физическая приёмка K4811 остаётся открытой.

| Функции | Источник | Модуль 2.x | Тип | Статус | Проверка перед done |
| --- | --- | --- | --- | --- | --- |
| F26 | Уточнения владельца и актуальный FM frontend/API | core + provider/yandex + playback/android + feature/shell | new | Полный раздел в ручной beta87, общий AudioService и текущий AccountAuth | [Проверки87](RADIO_2_5_VERIFICATION.md): API/эфир/коллекция на стенде, signed API28/TV29; реальный station POST ожидает приёмки |
| F19, базовая айдентика | Уточнение владельца 2026-10-01 | designsystem + launcher | redesign | Утверждены монограмма №4/r5 и палитра №1 «Оксид», внедрены в build60; широкий YM + Player2 и TV banner опубликованы в build61 | [Айдентика/палитры build60](BRAND_2_0_1_VERIFICATION.md), [широкий знак/build61](WIDE_BRAND_2_0_1_VERIFICATION.md); ресурсы и TV launcher проверены, импорт внешних скинов — M13 |
| F19, новый shell | S01/S11 только сценарии | designsystem, feature:shell | redesign | M3.3 local; [UI/build30](UI_LANDSCAPE_RAIL_VERIFICATION.md), [build31](M9_3_VERIFICATION.md) | Иерархия «Назад», двойной выход, детали/диалоги, шрифт 200% и короткое окно проверены. Левое меню в альбомной ориентации едино для всех разделов и сохраняет подписи при 200%; облачные экраны отдельно |
| F02 | ROADMAP, S08 и уточнение владельца13.11.2026 | core/UserProfiles+auth, library/local, playback, shell, appearance | new |2.8.0/140 добавляет именных пользователей/CRUD и персональное оформление поверх прежних сессий; [проверки](USER_PROFILES_2_8_0_VERIFICATION.md). M12.7/медленный restore сохранён |Стабильные ID/Keystore, отмена старых ответов, Pause при выборе, общий локальный каталог. Прежние3 ID мигрируют, guest-запрет входа снят. Облачная синхронизация профилей не добавлена; приёмка140 ожидается |
| F01 | S01/S04/S08 | core/auth + provider/yandex + shell | migration/refactor | M4.1 verification | Повторная сверка с 1.x: OAuth сохраняется до account/status, возвращены HTTP-заголовки и тайм-ауты, код переживает сетевой сбой. [Проверки](M4_1_VERIFICATION.md); живой вход подтверждается отдельно |
| F16 | ROADMAP; S05 как reference | library + local index + playback + shell | new | Реализовано: локальный/USB SQLite и адресный доступ build44–54; [M11.12/build55](M11_12_VERIFICATION.md) объединяет локальные/USB и Яндекс-результаты в одном каталоге и поиске. Проверены 17 сценариев на Android 15, 16 при шрифте 200% и шесть на Android TV, включая D-pad. Подписанный APK сохраняет данные при обновлении 54→55; фоновый WAV, системные кнопки и восстановление на паузе проверены отдельно. | JSON→SQLite сохраняет ID; ручной порядок — ссылки, волна — отдельная сессия с подготовкой следующего трека. Перенос 54→55 сохраняет каталог и позицию. Кэш только «Мне нравится». Выпускная регрессия M12.7 завершена |
| F17 | Утверждённый PLAN_2_3; S05 как reference | library/local + core + shell | new | Все три сценария реализованы в75–77 | [История75](RELEASE_2_3_0_VERIFICATION.md), [недавно добавленное76](RELEASE_2_3_1_VERIFICATION.md), [массовые действия77](RELEASE_2_3_2_VERIFICATION.md); настройки/данные сохраняются, приёмка владельцем учитывается отдельно |
| Скины | Уточнение владельца / M13 | designsystem + shell | new | Опубликованы в64 | [Формат](SKIN_FORMAT.md), [импорт/preview/откат и проверки](M13_VERIFICATION.md) |
| Языки | Уточнение владельца / M14 | localization + app + shell | new | Auto и восемь языков опубликованы в72 | [Проверки](M14_ALL_LANGUAGES_VERIFICATION.md); музыкальные данные не переводятся, English guide готов |
| F04/F05/F06 | S02 | playback + Android adapter | migration/refactor | M3.3 local | Play/pause/stop/seek/skip, repeat/shuffle, ручная очередь и checkpoints; недоступные ссылки сохраняются, возврат текущего трека на паузе. Native Media3 и фон проверены; физический USB и облачные сценарии отдельно |
| F03 | S03/S04 | core/MyWave + provider/yandex + playback | migration/refactor | M6 verification | Session/batch/feedback, продолжение, retry и следующая рекомендация; пауза, профиль, восстановление. В build50 активная Media3-очередь сокращена до предыдущего/текущего/следующего трека; отдельная история исключения повторов остаётся. [Правила](DECISIONS/ADR-011-wave-and-taste.md) |
| F25, источники/режимы | Прямое уточнение владельца 2026-10-06 | core/PlaybackOrigin + provider/rotor + playback + shell | extension | **2.4.0-build83** (реализовано82) | [ADR-041](ADR_041_WAVE_SOURCES_AND_LIST_MODES.md), [проверки](WAVE_SOURCES_2_4_VERIFICATION.md): seed всех четырёх объектов, session/feedback, paused restore; 101 JVM/80 native в beta82, расширенная регрессия и signed-проверки83 — [отчёт](RELEASE_2_4_0_VERIFICATION.md); физические модели отдельно |
| F25, жанровые волны в «Топе» | Прямое уточнение владельца 2026-11-19 | core/OnlineMusic + provider/YandexMusicApi + shell/OnlineScreen | extension | Тестовая сборка для 2.9.0 | Ранжированный ответ Яндекса и запуск с ключом жанра из результата. [Проверка](SEARCH_TOP_2_9_0_VERIFICATION.md) |
| F25, настройки волны | Прямое указание владельца 2026-10-06; современный API, а не готовый модуль1.x | core/WaveSettings + provider/YandexWaveApi + playback + shell | new | Beta81, stable83 | [ADR-040](ADR_040_WAVE_SETTINGS.md), [проверки](WAVE_SETTINGS_2_4_VERIFICATION.md); выбранные seeds/станция сохраняются, профиль/UID изолированы. Остальные источники/режимы реализованы82; при первом этапе81 не входили в задачу |
| F07 | S03/S06 + запрос владельца | core/MusicTaste + provider/yandex + shell | migration/refactor | M6 / M7.1 verification | Раздельные реакции трека/исполнителя, любимые альбомы; unlike не является block. Постоянный кэш подключён в M7.1 только для liked tracks |
| F08, офлайн F07 | S03/S06 | core/OfflineMusic + library:offline + app/OfflineSyncService | migration/refactor | M7.1 emulator / public API verified | Независимый ремонт аудио/обложки, отмена, unlike во время sync, profile/account scope, Media3 без сети. Личная коллекция ожидает приёмки. [Перенос](DECISIONS/ADR-015-liked-offline-sync.md) и [проверки](M7_1_VERIFICATION.md). [B-055](BUG_REPORT.md#b-055--синхронизация-офлайн-кэша-прерывается-при-сне-планшета) проверен локально с погашенным экраном и возвратом сети |
| F09 | S08/S04 | core/AudioQualityPreferences + provider:yandex + app + shell | migration/refactor | M7.2/build17, эмуляторы; личные битрейты открыты | Потоковая настройка охватывает «Мою волну» и обычные онлайн-треки; кэш «Мне нравится» имеет отдельную. Готовые файлы не меняются. [Перенос](DECISIONS/ADR-016-audio-quality.md), [проверки](M7_2_VERIFICATION.md) |
| F10/F12 | S01/S03/S04 | core/OnlineMusic + provider/yandex + playback + shell | migration/refactor | M5 verification | Чтение/запуск списков, поиск четырёх типов, детали и страницы; изоляция запросов и очередь. [Проверки](M5_VERIFICATION.md). Создание, append и удаление своих облачных списков F10 — [M7.3](M7_3_VERIFICATION.md), core/CloudPlaylists + YandexPlaylistApi; серверная приёмка отдельно |
| F11 | Запрос владельца + протокол клиента Яндекса, не реализация 1.x | core/CloudPlaylists + YandexPlaylistApi + shell | new | M7.4 verification | Переименование, удаление конкретного вхождения, перемещение одним diff; revision, сохранение повторов и перечитывание результата. [Решение](DECISIONS/ADR-018-cloud-playlist-editor.md), [проверки](M7_4_VERIFICATION.md); реальную запись принимает владелец |
| F25, прежний объём M6 | ROADMAP + запрос владельца | provider capability extensions | new | M6 partial verification | Рекомендованные плейлисты и любимые исполнители/альбомы реализованы; реальный аккаунт принимает владелец. Настройки настроения добавлены в beta81 (строка выше); волны по четырём объектам, режимы и переключатель реализованы в beta82; строка источников выше и [отчёт](WAVE_SOURCES_2_4_VERIFICATION.md) |
| F13/F14/F15 | S05 | local source + library | migration/refactor | M3.3 local | SAF + mounted-folder API28/29, rescan, unavailable; собственные плейлисты/избранное, встроенные обложки и ограниченный кэш без изменения оригиналов. Возврат источника проверен через DocumentsProvider; физический hot-plug отдельно |
| F18 | S07 / ClipWaveActivity | provider/yandex + feature:clips | migration/refactor | M9.1–M9.5 реализованы; [M9.6](M9_6_VERIFICATION.md) проверяет сегменты и 60 естественных окончаний на Android 15/TV | Сохранён владелец rotor-сессии для feedback, один следующий медиаресурс, повторный start после пустого /next и история до 40. Собственные HLS/DASH читаются Media3 до и после перехода. API-фикстуры и локальные сегменты не выдаются за новую live-приёмку Яндекса |
| F20 | S02 | playback/android MediaLibrarySession | migration/refactor | M8.1–M8.2/build22–23, эмуляторы; [M8.4](M8_4_VERIFICATION.md) boot emulator; CWG открыт | Media3 и platform MediaBrowser публикуют два источника 1.x; запуск и защита внешних URI проверены. MediaButtonReceiver запускает остановленную службу; восстановление после перезагрузки Android/TV эмуляторов проверено. Физические кнопки/boot/CWG ещё открыты. [Браузер](M8_1_VERIFICATION.md), [кнопки и фокус](M8_2_VERIFICATION.md) |
| F21/F22 | S09/ROADMAP | headunit/sidebar + shell/SideBarAccess | migration/refactor | [M10.1/build34](M10_1_VERIFICATION.md), [M10.2/build36](M10_2_VERIFICATION.md), [M10.3/build37](M10_3_VERIFICATION.md), [M10.4/build38](M10_4_VERIFICATION.md), [M10.5/build43](M10_5_VERIFICATION.md), Android 15 | Встроенное окно и разрешение реализованы. Зоны захвата невидимы, находятся под IME и пересчитываются при повороте; внешний контур со скосами 45° содержит круглые кнопки. Девять команд выбираются отдельно; сон и перезагрузка стоят перед обязательным сворачиванием, пустой набор выключает SideBar. K4811 volume/mute/Home/Back/меню/сон используют NWD-команды, Play/Pause — системную медиакоманду. Перезагрузка переносит подтверждение, однократный Binder transaction 0x1c/type 2 и обработку неизвестного результата из рабочего сценария 1.x. Владелец подтвердил его на K4811 в 1.x; физическая приёмка переноса в 2.x открыта; EQ/DSP относится к главному плееру, TS18-эвристика 1.x не переносится |
| F23 | S10/S11 | app/DiagnosticsJournal + shell/DiagnosticsScreen | migration/refactor | M8.3/build24, emulator verification | Фиксированные коды без секретов, ограничение размера, просмотр/очистка/экспорт Downloads. В stable78 добавлены типы/стек последнего crash без сообщений и системные причины завершения: [ADR-038](ADR_038_CRASH_DIAGNOSTICS.md). [Решение](DECISIONS/ADR-021-diagnostics.md), [проверки](M8_3_VERIFICATION.md); физическая приёмка отдельно |
| F24 | S10 | updater/android + app/UpdateCoordinator + shell/UpdateAccess | migration/refactor | [M12.1/build40](M12_1_VERIFICATION.md), [M12.2/build41–42](M12_2_VERIFICATION.md), [M12.3](M12_3_VERIFICATION.md), [M12.4/build48](M12_4_VERIFICATION.md), [M12.5/build49](M12_5_VERIFICATION.md), эмулятор Android 15; личная приёмка открыта | Собственный пакет/канал/манифест 2.x, GitHub/jsDelivr/Gcore, размер/SHA-256/подпись APK, сквозной Build и системная установка. Обновления 40→41 с GitHub и 41→42 с jsDelivr прошли через UI без сброса данных; build47→48 показал реальное автопредложение и установился. Build49 включает выбор новейшего валидного манифеста; опубликованные APK трёх узлов совпали по SHA-256, а Gcore @main временно отставал на build48. Клиент build49 нашёл build50 и установил его через системный установщик ([M12.6](M12_6_VERIFICATION.md)). [M11.8/build51](M11_8_VERIFICATION.md) проверил установку 50→51 кнопкой резервной загрузки и сохранение тестового каталога/позиции. M12.7 завершил регрессию; M12.8 подтвердил 56→57 через резервный UI, сохранение данных/позиции и отдельный stable-манифест. Сеть владельца проверяется отдельно |

## Порядок переноса

Для каждой функции: изучить рабочие inputs/outputs/ошибки1.x → определить
контракт2.x → реализовать поведение → проверить реальные ответы и подходящие
сценарии → записать результаты, неверные подходы и остаточные ограничения.
Сохранить отдельные package, данные, профили и канал обновлений.

Облачная синхронизация профилей не реализована и не входит в текущий план.
История профиля, недавно добавленная музыка и массовые действия уже реализованы;
наличие экрана само по себе не служит доказательством работоспособности.
[Текущий статус и приёмка](PROJECT_STATUS.md) · [Журнал](WORK_JOURNAL.md).

Beta94 уточняет F18/F19: внешняя ClipActivity не заменяет Compose-раздел;
Back/Close возвращают прежний экран, disk return route переживает process death.
Алгоритмы клипов/аудио1.x не менялись. F26/FM использует только автоматическую
догрузку в каруселях/сетке, с явным Retry после ошибки.
[Реализация и проверки](CLIP_BACK_2_5_VERIFICATION.md).

Beta95 — уточнение F18/F19/F26 без переноса нового алгоритма1.x: общий порт
доступности и grace в core, default network adapter в app, сообщения в shell/
native clip overlay. Локальные/USB/офлайн функции от порта не зависят;
reconnect заменяет pending online запрос. [Проверки](INTERNET_2_5_VERIFICATION.md).

Stable97: ShellApp читает route через delegated derivedStateOf: навигация и Back
в одном кадре не используют прежний экран. [B-017](AUDIT_2_5_RELEASE.md).
