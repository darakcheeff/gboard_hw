# gboard_hw (`com.tech.gbhw`)

Адаптация клавиатуры Gboard (`13.8.07.597073932-release-arm64-v8a`) для работы на устройствах Huawei (EMUI / HarmonyOS) без Google Mobile Services (GMS).

## Основные цели проекта
- Переименование пакета в `com.tech.gbhw` (исключение конфликтов с системными/Play Store пакетами)
- Объединение App Bundle split-APK в единый монолитный APK без зависимостей от Play Core
- Удаление телеметрии (`Clearcut`, `UsageReporting`, `Primes`, `DroidGuard`, `Firebase`, `GoogleHelp`) и фоновых GMS-сервисов (`Brella`, `Phenotype`)
- Сохранение локального обучения слов и личного словаря (`Personal.*.dict`, `UserHistory.*.dict`)
- Работа голосового ввода (`NewS3` / `S3`) и встроенного переводчика (`TwsTranslator`) без GMS через `JavaCronetProvider` / `OkHttp`
- Замена облачной синхронизации Google на локальный экспорт/импорт настроек и словарей в `.zip`-файл

## Документация
- [План доработки](implementation_plan.md)
- [План тестирования на живом устройстве](testing_plan.md)
