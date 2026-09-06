# VRAWTEX Resource Packs

Клиентский мод для **Minecraft 1.21.1 + NeoForge**, который загружает `.vtp`
texture-pack контейнеры, созданные командой `vrawtex atlas --minecraft`, как
обычные resource packs.

Мод читает VTP header `vrawtex.texture_pack` версии 1, декодирует вложенные
VRAWTEX v1/v2 atlas blobs с MessagePack metadata `vrawtex.minecraft_atlas`
версии 2 и подключается к клиентскому загрузчику Minecraft. U8 идёт напрямую в
`NativeImage`; U16 округляется до RGBA8 на последнем шаге, потому что
Minecraft 1.21.1 загружает текстуры как 8-битные samples. Промежуточного PNG
encode/decode нет.
`.png.mcmeta` остаётся обычным metadata-ресурсом, поэтому анимации продолжают
работать ванильным путём.

## Как собрать мод

Нужен JDK 21:

```bash
./gradlew build
```

Если рядом с проектом лежит локальная папка `jdk21/`, можно запускать так:

```bash
JAVA_HOME=$PWD/jdk21 PATH=$PWD/jdk21/bin:$PATH ./gradlew build
```

Готовый файл:

```text
build/libs/vrawtex-1.1.0.jar
```

Его нужно положить в `mods` клиента NeoForge 1.21.1.

## Как собрать и включить VRAWTEX-пак

Исходный resource pack должен иметь обычную структуру Minecraft:

```text
my-pack/
├── pack.mcmeta
└── assets/
    └── minecraft/
        └── textures/
            └── ...
```

Соберите pack исходной Rust-утилитой:

```bash
vrawtex atlas --minecraft \
  --name "My Pack" \
  --desc "Short description" \
  --ico my-pack/pack.png \
  -o my-pack.vtp \
  my-pack/
```

Положите `my-pack.vtp` в папку Minecraft:

```text
.minecraft/resourcepacks/my-pack.vtp
```

После запуска откройте **Настройки → Наборы ресурсов** и включите пакет
с именем из `--name`.

Можно также положить `.vtp` внутрь папки обычного resource pack. Тогда
Minecraft покажет обычный pack и отдельный VTP texture pack; для моделей,
шейдеров, звуков и прочих не-текстурных файлов нужно включить оба.

## Что поддерживается

- VTP texture-pack container v1.
- Один или несколько VRAWTEX atlas blobs внутри одного `.vtp`.
- VRAWTEX container v1 и v2, planar RGB/RGBA U8 и U16LE.
- `none`, `delta`, `up`, `paeth` predictors.
- Все текущие color transforms и alpha modes.
- Minecraft atlas metadata v2.
- `.png.mcmeta`, orphan `.png.mcmeta` и overlays для текущего pack format.
- Прямая загрузка RGBA8 в `NativeImage` через client mixin на
  `NativeImage.read(...)`, поэтому работают atlas-, GUI-, font- и прочие
  vanilla-пути чтения текстур.
- Pack icon из VTP header для `png`; `vrawtex` icon идёт через тот же direct
  `NativeImage` path.
- Строгая проверка atlas dimensions, entry count, metadata schema и
  непересекающихся VTP blob ranges.
- Legacy `.vrawtex` atlas-файлы пока тоже поддерживаются.
- Поиск `.vtp` и `.vrawtex` на глубине до четырёх каталогов внутри
  `resourcepacks`.

## Текущие ограничения

- Мод видит отдельные `.vtp`/`.vrawtex` файлы и такие файлы внутри распакованных
  папок, но пока не ищет их внутри `.zip`.
- VTP-pack содержит только текстуры, `.png.mcmeta` и pack icon. Остальные файлы
  исходного resource pack должны оставаться в обычном pack.
- Atlas blobs пока полностью декодируются при обнаружении pack, но VTP больше
  не загружается целиком и blobs читаются из файла по одному диапазону. При
  загрузке конкретного спрайта его rect копируется из atlas RGBA8 в новый
  `NativeImage`, который дальше забирает стандартный Minecraft pipeline.
- Старые VTP с `raw` icon blob загружаются без иконки. Текущий vrawtex CLI
  автоматически преобразует RAW/DNG/JPEG/JXL icon input в VRAWTEX icon blob.
- `VRAWANM` не используется для vanilla resource-pack анимаций: Minecraft
  продолжает читать вертикальную texture strip и встроенный `.png.mcmeta`.

## Проверка

```bash
./gradlew test build
```

Тесты проверяют все predictors на промежуточной alpha, 1-bit alpha mask,
U16LE с округлением в RGBA8, color transforms, MessagePack-схему
minecraft-atlas и VTP header/layout.
