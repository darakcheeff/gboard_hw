# План доработки Gboard 13.8.07 для Huawei без GMS

## Уточнение по «обучению» и синхронизации
- **Локальное обучение слов сохраняется полностью**: запоминание новых слов, подсказки и история ввода (`Delight5Facilitator`, `PersonalLanguageModelUpdater`, файлы `Personal.*.dict`, `UserHistory.*.dict`) работают **полностью локально** и не зависят от GMS.
- **Отключается только `Brella` (`com.google.android.gms.learning`)**: это фоновое федеративное обучение Google, отправляющее обезличенные обновления на `federatedcompute-pa.googleapis.com` через GMS. Его удаление не затрагивает локальный словарь и обучение слов.
- **Экспорт/импорт в файл**: в `13.8.07` уже встроены `PersonalDictionaryExportFileCreator` и `PersonalDictionaryImporter` (экспорт/импорт личного словаря в `PersonalDictionary.zip`), а также `FileBackupRestoreHelper`. В рамках плана мы удаляем облачный `BackupAgent` / Google Auth и добавляем/активируем локальный экспорт/импорт настроек и словарей в файл.

---

## Этап 0. Подготовка инструментария (на хосте)
Сейчас в системе установлены только `python3` и `unzip`. Для модификации и пересборки APK потребуются:
1. `openjdk` (Java 17+)
2. `APKEditor` (для чистого слияния 4 split-APK в один монолитный APK)
3. `apktool` + `baksmali`/`smali` (для правки `AndroidManifest.xml`, ресурсов и DEX/smali)
4. `apksigner` / `zipalign` (из Android SDK build-tools для выравнивания и подписи итогового APK)

---

## Этап 1. Слияние сплитов, смена пакета (`com.tech.gbhw`) и отвязка от Play Store
Исходные файлы:
- `Gboard  13.8.07.597073932-release-arm64-v8a.apk`
- `Gboard  13.8.07.597073932-release-arm64-v8a-split_brella_feature_split.apk`
- `Gboard  13.8.07.597073932-release-arm64-v8a-split_tenoranimation_feature_split.apk`
- `Gboard  13.8.07.597073932-release-arm64-v8a-split_config.xxxhdpi.apk`

Действия:
1. Объединить базовый APK, `split_config.xxxhdpi.apk` и `split_tenoranimation_feature_split.apk` в один APK (сплит `brella_feature_split` с `libtensorflow_jni.so` можно не включать, если отключаем Brella).
2. Сменить имя пакета с `com.google.android.inputmethod.latin` на `com.tech.gbhw` (включая `AndroidManifest.xml`, `authorities` у всех `ContentProvider` — `com.tech.gbhw.fileprovider`, `com.tech.gbhw.appcontext.provider`, `com.tech.gbhw.inputactionprovider` и т.д., а также `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`).
3. В `AndroidManifest.xml` удалить:
   - `isSplitRequired="true"`
   - `com.android.vending.splits.required`
   - `PlayCoreMissingSplitsActivity`
3. В smali заглушить проверки `SplitInstallManager` / `PlayCore`, чтобы Gboard считал все модули установленными локально.

---

## Этап 2. Удаление телеметрии, GMS-сервисов и Google-синхронизации
1. **Телеметрия и аналитика**:
   - Удалить/заглушить `ClearcutLogger` (`com.google.android.gms.clearcut.*`), `UsageReporting` (`com.google.android.gms.usagereporting.*`), `Primes` (`LifeboatReceiver`, `com.google.android.libraries.performance.primes.*`), `DroidGuard` (`com.google.android.gms.droidguard.*`), `GoogleHelp` / `Feedback` и `FirebaseDynamicLinkRegistrar`.
2. **Фоновые GMS-сервисы и Phenotype**:
   - Отключить в `AndroidManifest.xml` и инициализации `ImeLatinApp` запуск `Brella` (`GboardBrellaFatSdkConfig`, `InAppJobService`, `SpeechPrecomputedFeatureExampleStoreService`, `NWPSanityCheckEvalExampleStoreService`) — **локальный словарь и обучение слов при этом остаются нетронутыми**.
   - Отключить `PhenotypeMetadataHolderService`, `PhenotypeUpdateBackgroundBroadcastReceiver`, `AccountRemovedBroadcastReceiver`.
   - Заглушить `GoogleApiAvailability.isGooglePlayServicesAvailable()` (возврат `0` / `SUCCESS` там, где не требуется реальный GMS, и скрытие диалогов «Обновите сервисы Google Play»).
3. **Синхронизация через Google-аккаунт**:
   - Удалить из `AndroidManifest.xml` `backupAgent="com.google.android.libraries.inputmethod.backup.BackupAgent"`, `SignInHubActivity`, `RevocationBoundService`, разрешение `GET_ACCOUNTS` и привязку к `com.google.android.gms.auth.*`.

---

## Этап 3. Сетевой стек, голосовой ввод и переводчик без GMS
1. **Сетевой транспорт (`Cronet` -> `JavaCronetProvider` / `OkHttp`)**:
   - В `CronetEngineProvider` / `CronetProviderFactory` пропустить попытки загрузки `PlayServicesCronetProvider` / `GmsCoreCronetProvider` (через GMS Dynamite) и `ProviderInstallerImpl`, принудительно используя встроенный `JavaCronetProvider` и `CronetWithOkHttpFallbackTransport`.
   - Это одновременно обеспечит работу сети для **переводчика** (`TwsTranslator` -> `/translate_a/single?...`), **загрузки языков** (`Superpacks`), **рукописного ввода** и **GIF/Tenor**.
2. **Голосовой ввод без AGSA и GMS**:
   - В `VoiceImeExtension` / `SpeechRecognitionFactory` обойти проверку наличия Google App (`com.google.android.googlequicksearchbox`) и `SystemVoiceImeLauncher`.
   - Зафиксировать флаги для использования встроенного сетевого распознавателя `NewS3` (`enable_new_s3_recognizer = true`, эндпоинт `speechs3proto2-pa.googleapis.com:443` с уже зашитым `X-Goog-Api-Key` и `libogg_opus_encoder.so`) либо классического `S3` (`https://www.google.com/m/voice-search/up|down`), как на часах.
   - Отключить `VoiceDonation` / `AuditRecordHelper` (`com.google.android.gms.audit.*`), чтобы не требовался Google-аккаунт.
3. **Переводчик (`TwsTranslator`)**:
   - Проверить `TranslateUIExtension` и `ServerStatusMonitor`, чтобы кнопка переводчика не блокировалась проверками GMS/Phenotype, и убедиться, что запросы `/translate_a/single` идут через `JavaCronetProvider`/`OkHttp`.

---

## Этап 4. Локальный экспорт/импорт настроек и словаря в файл
1. Проверить работу встроенного экспорта/импорта личного словаря (`PersonalDictionaryExportFileCreator` / `PersonalDictionaryImporter` -> `PersonalDictionary.zip`).
2. Заменить удалённую облачную синхронизацию на локальный экспорт/импорт резервной копии в `.zip`-файл (на базе `FileBackupRestoreHelper` + системный выбор файла `ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT`):
   - Настройки клавиатуры (`SharedPreferences` / `protodatastore`)
   - Личные словари и выученные слова (`files/personal/`)

---

## Этап 5. Сборка, подпись и тестирование на Huawei без GMS
1. Выровнять (`zipalign`) и подписать собранный APK (`apksigner`).
2. Проверить установку на устройстве Huawei без GMS (или через `adb install`), протестировать:
   - Запуск без падений и диалогов GMS;
   - Локальное запоминание новых слов и подсказки;
   - Голосовой ввод через Google (на разных языках);
   - Встроенный переводчик;
   - Загрузку языков и свайп-ввод;
   - Экспорт/импорт настроек и словаря в файл;
   - Отсутствие фоновых попыток обращения к GMS и телеметрии в `logcat`.
