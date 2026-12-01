# NestworldCore — довідник адміністратора

Один спільний світ в одній JVM, порізаний на region-потоки. Цей файл —
коротка довідка по командах, конфіг-прапорцях і файлах стану. Архітектуру й
план див. у [ROADMAP.md](../ROADMAP.md).

## Команди (`/nestworld …`, права рівня 2+)

| Команда | Дія |
|---|---|
| `status` | Активні регіони: межі, вартість (мс), к-сть ентіті, deferred, heat-хотспоти; серверний MSPT/TPS |
| `borders` | Перемкнути візуалізацію кордонів регіонів частинками (END_ROD, радіус 96) |
| `split <id>` | Примусово розрізати регіон (ручні спліти пінуються — не зливаються авто) |
| `merge <a> <b>` | Злити два сусідні (siblings у BSP) регіони |
| `pins` | Показати всі піни (типи ентіті / типи BE / неймспейси модів) |
| `pin <type>` | Пінити тип ентіті **або** BE на main-потік (авто-визначення) |
| `unpin <type>` | Повернути тип на region-потоки |
| `pinmod <ns>` | Пінити **тіки** всіх ентіті й BE неймспейсу (не весь код мода) |
| `unpinmod <ns>` | Зняти пін з неймспейсу |
| `spark …` | In-game spark через standalone-агент (лише коли мода spark немає) |

**Пінінг** — механізм сумісності для **тіків**: тіки вибраних типів (`pin`) або всіх
типів мода (`pinmod`) виконуються на main-потоці, а не region-паралельно (ціною
паралелізму цих типів). Пінінг **не** серіалізує сам по собі callback-и, capability-виклики,
оновлення блоків (neighbour/shape/place/remove), scheduled/random тіки, block events,
Forge-події та інше синхронне виконання поза тіком; `pinmod` не гарантує, що весь код
мода виконується на main. Ефект із наступного тіку. Нуль накладних витрат, коли нічого
не запінено. Контракт: `docs/contracts/CORE-PIN-DOMAIN-COMPLETENESS-001-audit.md`.

## Конфіг-прапорці (`-Dnestworld.*`)

Передавати JVM-у. У dev-сервері через gradle — найнадійніше через
`JAVA_TOOL_OPTIONS="-Dnestworld.x=y"`.

| Прапорець | Деф. | Призначення |
|---|---|---|
| `layoutSaveIntervalTicks` | `6000` | Період пере-збереження розкладки регіонів (тіків); пише лише при зміні топології |
| `timingLog` | `true` | Фазовий тайминг-лог раз/200 тіків; `false` глушить у проді |
| `autoPin` | `false` | Авто-пінити тип ентіті, що повторно крашить region-потік |
| `autoPinThreshold` | `20` | К-сть помилок типу до авто-піну |
| `regionEntityBudgetMs` | `40` | Бюджет ентіті-раунду регіону (мс); решта — round-robin на наступний тік. НЕ ставити <25 (поріг сплітів) |
| `maxMinecartPush` | `8` | Кап O(n²)-колізій вагонеток (точкові хотспоти) |
| `maxEntityPush` | `8` | Те саме для човнів/живих мобів (для мобів ефективний ліміт = maxEntityCramming) |
| `cutHeatWeight` | `0.15` | Вага block-tick щільності у скорингу ліній розрізу |
| `beTracePos` | — | `x,y,z`: трасувати збір/виконання конкретного BE (діагностика) |
| `spark.jar` | — | Шлях до spark-standalone-agent.jar для SparkBridge |

## Chunk-gen / forceload прапорці (`-Dnestworld.*`)

Захист від зависання watchdog (60с) при масовому `/forceload` чи генерації
свіжого рельєфу. Детальна історія й обґрунтування — [GEN_SPIKE.md](GEN_SPIKE.md)
(англійською, Layer 4-8).

| Прапорець | Деф. | Призначення |
|---|---|---|
| `forceloadWaitTimeoutMs` | `20000` | Скільки `/forceload add` чекає на завершення генерації, перш ніж повернути відповідь і продовжити генерацію у фоні. `0` = чекати без ліміту (ванільна поведінка, НЕ рекомендовано на важкому паку) |
| `chunkGenBudget` | `0` | Кап на к-сть FULL/ticking-промоушенів чанків за тік (`DistanceManager.runAllUpdates`). `0` = без ліміту |
| `chunkGenAdmitBudget` | `0` | ТЕМП прийому нових (chunk,status) завдань генерації у вікно ~1 тік, лише для bulk (не-гравцівських) запитів. `0` = без ліміту |
| `chunkGenAdmitInflightCap` | `0` | **Незалежна від темпу** стеля к-сті одночасно "прийнятих, але не завершених" завдань — захищає від накопичення беклогу через СЕРІЮ сплесків. `0` = без стелі (лише темп пасує прийом). **Діє лише коли `chunkGenAdmitBudget` теж > 0** — інакше весь гейт обходиться повністю. До 2026-08-07 це було ОДНЕ й те саме число з `chunkGenAdmitBudget`, що серіалізувало навіть звичайний forceload на 20+с — див. GEN_SPIKE.md Layer 8 |
| `chunkGenMaxConcurrent` | `0` | Кап паралельних CPU-важких `generate()`-викликів (NOISE/SURFACE/CARVERS/FEATURES) на весь пул воркерів. `0` = без ліміту |
| `chunkGenFeaturesMaxConcurrent` | `0` | Те саме, окремо для FEATURES (може бути значно дорожчим за інші статуси на важких паках) |
| `worldgenShards` | `1` | К-сть паралельних worldgen-mailbox'ів (ванільно — один на весь вимір, тому реальна генерація ЗАВЖДИ послідовна незалежно від к-сті ядер, поки це `1`) |

**Практична порада:** на звичайному forceload-навантаженні (заявки чанк-лоадерів,
FTBChunks-подібні моди) залишай `chunkGenAdmitInflightCap` невстановленим (unlimited) —
сам `chunkGenAdmitBudget`-темп вже достатньо захищає від справді екстремальних
стекованих сплесків (перевірено: 5×256 чанків підряд без крашу). Вмикай стелю
лише якщо власний стрес-тест на своєму залізі показав, що самого темпу
недостатньо — і бери значення з ТОГО тесту, не з дефолту.

## Self-test / дев-прапорці

| Env / `-D` | Дія |
|---|---|
| `NESTWORLD_AUTOSPLIT=<tick>` | Форс-спліт на тіку N, мердж +600 (повний цикл) |
| `NESTWORLD_RANDOMTICK_TEST=<speed>` | Гнати random ticks у чанк (0,0) (ваніла гейтить на гравця) |
| `NESTWORLD_CUT_TEST` / `-Dnestworld.cutTest` | Детермінований тест скорера розрізів |
| `NESTWORLD_AUTOPIN_TEST` / `-Dnestworld.autoPinTest` | Тест порогу авто-піну |
| `NESTWORLD_LAYOUT_TEST` / `-Dnestworld.layoutTest` | Round-trip тест серіалізації BSP-дерева |

Усі self-test'и логують `[… SELF-TEST] PASS/FAIL` при старті.

## Файли стану (`<world>/data/`)

| Файл | Вміст |
|---|---|
| `nestworld-regions.dat` | Збережене BSP-дерево (NBT). Сервер стартує одразу в цю топологію — без cold-start фризу. Відсутній/битий → fallback на 1 регіон |
| `nestworld-pins.txt` | Запінені типи ентіті (один registry-id на рядок, людино-редаговано) |
| `nestworld-be-pins.txt` | Запінені типи block entities |
| `nestworld-pinned-mods.txt` | Запінені неймспейси модів |

Текстові піни-файли можна редагувати вручну (застосуються при старті) або через
команди (записуються одразу).

## Піни: світ, config і сесія (CORE-PINS-CONFIG-001 / CORE-PINS-SESSION-001)

Ефективний набір пінів = **world ∪ config ∪ session**. Планувальник бачить їх однаково (той самий шлях, що
й `pinmod` на живому сервері: ефект із наступного тіку, той самий bump `pinsVersion`/кешу BE-політики).

| Джерело | Де | Хто змінює | Зберігається |
|---|---|---|---|
| world | `<world>/data/nestworld-pinned-mods.txt`, `nestworld-be-pins.txt`, `nestworld-pins.txt` | команди, авто-пін, руками | так (як і раніше) |
| config (базові) | `config/nestworld/pinned-mods.txt`, `pinned-block-entities.txt`, `pinned-entities.txt` | лише руками / кампанія оновлення `config/` | файл read-only для ядра |
| session | `NestworldApi.pinModForSession(ns, reason)` з аддона | аддон | ніколи (лише цей JVM) |

- Формат config-файлів той самий, що й у world-файлів: один id/неймспейс на рядок, порожні рядки й `#` пропускаються,
  рядки обрізаються (`trim`); неймспейси модів — як є, id типів — через `ResourceLocation` (невалідні → WARN, пропуск).
  Немає файлу → немає базових пінів і жодного рядка в лозі. Є файл → один INFO-рядок:
  `Loaded N base pinned mod namespace(s) from config: [...]` (а також `… block-entity type(s) …`, `… entity type(s) …`).
  Читаються в тій самій точці старту, що й world-файли (`loadMods`/`loadBe`/`load`). Так шаблонні флоти серверів
  отримують піни через звичайну роздачу `config/`, не чіпаючи `world/`.
- Config- і session-піни **ніколи не записуються** у world-файли (авто-пін, `pinmod`, `unpin*` пишуть лише
  world-записи, як і раніше).
- `unpinmod <ns>` / `unpin <type>` на базовому піні: відмова «stays pinned: it comes from config/nestworld/… and cannot be
  removed at runtime». На session-піні: «stays pinned: it is a session pin requested by <reason> and stays for this run».
  Якщо пін і з world, і з config/session — world-запис видаляється, пін лишається (відповідь це каже).
- `/nestworld pins` додає походження в кінці кожного рядка: `  ae2 [world]`, `  mekanism [config]`,
  `  foo [world+session: myaddon]`. Рядок `Loaded N pinned mod namespace(s): [...]` (world-файл) тепер закінчується
  на ` (origin=world)`; так само для entity/BE.
- Session API (`net.nestworld.api.NestworldApi`):
  `pinModForSession(String ns, String reason)` — ідемпотентний, з будь-якого потоку, ніколи не кидає; виклик до
  завантаження пінів ставиться в чергу й застосовується при `loadMods` (повертає `true`); якщо неймспейс уже запінений
  world/config — `true`, походження не змінюється. При першому застосуванні: INFO
  `Session pin: mod '<ns>' ticks on main for this run (<reason>)`. `isModPinned(ns)` — будь-яке походження;
  `sessionPinnedMods()` — незмінний знімок `ns → reason`. Ядро не знає, хто викликає (правило 7).
  `CORE_API_LEVEL` = 2 (`nestworld.coreApiLevel`).
- Self-test: `NESTWORLD_AUTOPIN_TEST` / `-Dnestworld.autoPinTest` → `[BASE/SESSION PINS SELF-TEST] PASS/FAIL` (тимчасові
  файли й приватний реєстр сесії; неймспейси `nwselftest_*` у лозі — це тест).

## Безпечна зупинка (важливо для важких паків)

На важкому модпаку `stop` іноді доводить сервер до збереження світу й друку "Stopped",
але сам JVM-процес не виходить — тримає пам'ять, поки не вб'єш вручну. Причина: JVM
виходить лише коли всі **не-daemon** потоки завершились, а якийсь мод міг створити
`ExecutorService`/`Timer` і не зупинити його на `FMLServerStoppingEvent`. Це проблема
конкретного мода, не ядра — але непередбачувано, який саме з сотень модів винен.

Рекомендований підхід — зупиняти з таймаутом і примусовим убивством:
```bash
rcon_send stop   # твій спосіб надіслати "stop" (RCON/screen/tmux stdin)
deadline=$(( $(date +%s) + 60 ))
while kill -0 "$PID" 2>/dev/null; do
    if [ "$(date +%s)" -ge "$deadline" ]; then
        jstack "$PID" > "hang-$(date +%Y%m%d-%H%M%S).txt" 2>&1 || kill -3 "$PID"
        kill -9 "$PID"
        break
    fi
    sleep 2
done
```
`jstack`/`kill -3` перед примусовим убивством — не пропускай цей крок: він виводить повний
дамп потоків, з якого одразу видно, ЯКИЙ саме потік (і, за назвою пакета, який мод) блокує
вихід. Без цього дампу причина лишається здогадкою назавжди.
