# WARP Pool for Android

[![Build Android APK](https://github.com/freedoomnet/warp-pool-android/actions/workflows/build.yml/badge.svg)](https://github.com/freedoomnet/warp-pool-android/actions/workflows/build.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Android 10+](https://img.shields.io/badge/Android-10%2B%20(API%2029)-3ddc84.svg)](https://developer.android.com/about/versions/10)

Сканер эндпоинтов Cloudflare WARP для Android. Собирает пул из 20+ зарубежных нод на ядре [`vernette/warpscout`](https://github.com/vernette/warpscout) и отдаёт готовый конфиг для **FlClash / FlClashX** (и других клиентов на ядре Mihomo) либо список `proxies:` для **Throne**.

## Что умеет

- **Фильтрация по умолчанию.** Российские узлы исключены (`-exclude-country RU`, `-exclude-node DME`) — меньше шансов попасть под блокировки РКН/ТСПУ и троттлинг 16 КБ.
- **Адаптивный каскад пресетов.** Проверяет `AWG 3.1` по очереди (`quic` → `stun` → `sip` → `rand`), при неудаче запускает автоподбор `find-junk`, затем `AWG 2.0`. Автоперехода на MASQUE нет.
- **Готовый профиль Mihomo.** Добавляет группы `WARP-Auto` (`url-test`) и `WARP-Select`, ставит `mtu: 1280`, сохраняет в `Download/warp_pool.yaml` и импортирует в FlClash одним нажатием (`flclash://install-config`).
- **Личный прокси для ИИ (опционально).** Вставляете свой YAML-блок (AmneziaWG, VLESS и т.п.) — запросы к ChatGPT, Claude, Gemini, Cursor, OpenRouter идут через него, остальной трафик через пул WARP. Домены прописаны как `DOMAIN-SUFFIX` прямо в конфиге, поэтому `GEOSITE.dat` не нужен.
- **WARP-in-WARP (опционально).** Вложенный скан через внешний узел (`-through`): в итоговом YAML внешний прокси добавляется один раз, а все внутренние ноды ссылаются на него через `dialer-proxy` (цепочка собирается в Mihomo/FlClash). Если вложенный скан ничего не нашёл, сохраняется обычный пул с предупреждением.
- **Локальное шифрование.** WARP-аккаунт и личный прокси хранятся в **Jetpack DataStore + Google Tink (Android Keystore)**, AES256-GCM.
- **Режим «только `proxies:`»** — блок без `proxy-groups` и `rules`, чтобы вставить в конфиг Throne или десктопного клиента.

## Требования

- Android 10 или новее (minSdk 29, targetSdk 36).
- Клиент на ядре Mihomo: [FlClash](https://github.com/chen08209/FlClash) / FlClashX, либо Throne для режима `proxies:`.
- Перед сканированием **выключите активный VPN** — иначе измеряться будут узлы внутри туннеля. Приложение предупредит, если увидит VPN.

## Установка

1. Откройте [Releases](https://github.com/freedoomnet/warp-pool-android/releases) и скачайте APK из последнего релиза.
   Либо соберите сами: **Actions → Build Android APK → Run workflow**, готовый APK лежит в артефактах запуска.
2. Разрешите установку из неизвестных источников и поставьте APK.
   Если релизные секреты не настроены, APK подписан тестовым ключом — для личного использования этого достаточно.

## Использование

1. Выключите VPN и откройте приложение.
2. На вкладке **«Скан»** нажмите **«Запустить скан»**. При первом запуске приложение само зарегистрирует WARP-аккаунт и соберёт 20 уникальных зарубежных нод.
3. Дождитесь статуса **«Конфиг готов»** и выберите нужное действие:
   - **«Импорт в FlClash»** — откроет клиент с уже подставленным конфигом (фиксированный порт `127.0.0.1:18923`);
   - **«В Загрузки»** — сохранит `warp_pool.yaml` в `Download/`;
   - **«AWG .conf»** / **«.conf»** у узла — сохранит профиль AmneziaWG в `Download/warp_awg.conf` и откроет меню «Поделиться»;
   - **«Поделиться»** — отправит файл в другое приложение.
4. Если сканирование прервалось или узлы не подошли, нажмите **«Остановить»** и запустите заново: пул собирается заново, старый конфиг перезаписывается.

### Настройки

Вкладка **«Настройки»**:

| Параметр | Что делает |
| --- | --- |
| Узлов (count) | Сколько рабочих нод оставить в пуле |
| Выборка (sample) | Сколько кандидатов проверять |
| Таймаут пресета (с) | Сколько ждать ответа на один пресет |
| Исключить страну / узел | Фильтры по умолчанию `RU` и `DME` |
| Только блок `proxies:` | Убрать `proxy-groups` и `rules` (Throne, ПК) |
| AI-домены через личный прокси | Включить маршрутизацию ИИ-доменов на ваш прокси |
| YAML-блок личного прокси | Один раз вставить свой прокси (VLESS, AmneziaWG и др.) |
| WARP-in-WARP (-through) | Вложенный скан через внешний узел; если поле внешнего узла пустое — берётся первый найденный узел |
| Редактор DNS | Добавить в подписку блок `dns:` (`default-nameserver`, `nameserver`, опционально интеллектуальный DNS для ИИ-доменов) |
| Списки доменов для AI | Встроенный список, готовые списки с GitHub-каталога и свои домены (через запятую или с новой строки) |
| Аккаунт WARP | Импорт `warpscout-account.json`, копирование, сброс |

### Что получается на выходе

`warp_pool.yaml` — обычный конфиг Mihomo:

- `dns:` — при включённом редакторе DNS: `default-nameserver`, `nameserver` и `nameserver-policy` для ИИ-доменов;
- `proxies:` — пул WARP-нод (AmneziaWG 3.1 / 2.0) с `mtu: 1280`; в режиме WARP-in-WARP — внутренние ноды с `dialer-proxy` на один общий внешний прокси (`outer_*`);
- `proxy-groups:` — `WARP-Auto` (`url-test`) и `WARP-Select` (`select`);
- `rules:` — маршрутизация, включая `DOMAIN-SUFFIX` для ИИ-сервисов (через личный прокси или `DIRECT`).

Экспорт **«AWG .conf»** создаёт `[Interface]`/`[Peer]` AmneziaWG-профиль для импорта в AmneziaVPN или проводник.

## Сборка

### GitHub Actions (без Android Studio)

Workflow `.github/workflows/build.yml` запускается вручную (**Actions → Build Android APK → Run workflow**) или по тегу `v*`.

- Вход `abi_mode`: `arm64-v8a` (по умолчанию) или `universal` (`arm64-v8a` + `armeabi-v7a`).
- Тег `v*` дополнительно публикует подписанный `app-release.apk` в Releases.
- Подпись релиза — через секреты **Settings → Secrets and variables → Actions**:

| Секрет | Содержимое |
| --- | --- |
| `KEYSTORE_BASE64` | ваш `.jks`/`.keystore` в base64 |
| `KEYSTORE_PASSWORD` | пароль хранилища |
| `KEY_ALIAS` | алиас ключа |
| `KEY_PASSWORD` | пароль ключа |

Без этих секретов собирается debug APK с тестовой подписью.

### Локально

Нужны Go 1.25+, JDK 17, Android SDK (API 36, build-tools 36.0.0) и NDK `28.2.13676358`:

```bash
./scripts/build-mobile.sh                    # Go-ядро → android/app/libs/core.aar
cd android && gradle assembleDebug           # APK
gradle assembleDebug -PabiFilter=universal   # обе ABI
gradle testDebugUnitTest                     # unit-тесты
```

`scripts/prepare_warpscout.py --tag v0.19.0` подтягивает исходники warpscout в `warpscout-src/` — это делает CI, локально скрипт тоже можно запустить вручную.

## Структура проекта

```
android/                 Android-приложение (Kotlin, Jetpack Compose)
  app/src/main/java/io/github/warppool/
    ui/                  экран «Скан» и «Настройки», ViewModel
    service/ScanService  запуск сканирования и разбор событий
    data/                YAML-сборка, экспорт, шифрованное хранилище
go-core/mobileapi/       обёртка над warpscout для gomobile bind
scripts/                 подготовка ядра и сборка AAR
.github/workflows/       сборка APK и публикация релизов
```

## Приватность

Приложение не отправляет данные на сторонние серверы: сканирование идёт напрямую к эндпоинтам Cloudflare, конфиг собирается на телефоне. WARP-аккаунт и личный прокси шифруются ключом из Android Keystore и не покидают устройство.

## Ограничения

- Только `arm64-v8a` в сборке по умолчанию; для старых устройств выбирайте `universal` или `armeabi-v7a`.
- Нет автоперехода на MASQUE: если WARP-эндпоинты недоступны, сканирование просто не найдёт рабочие ноды.
- Конфиг перезаписывается при каждом новом сканировании.

## Лицензия и атрибуция

- Код проекта — **MIT**, см. [`LICENSE`](LICENSE).
- Ядро сканирования подтягивается при сборке из [`vernette/warpscout`](https://github.com/vernette/warpscout) (MIT, автор Nikita S. [@vernette](https://github.com/vernette)).
