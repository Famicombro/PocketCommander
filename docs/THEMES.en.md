# Pocket Themes — create a custom theme

[Русский](THEMES.ru.md) · **English** · [Project](../README.en.md)

**Pocket Commander 1.0.9 · Build 247**

A `.pctheme` file is a text palette shared by both panels. It colors backgrounds, text, folders, the cursor, menus and dialogs. Font size, corner rounding, animations, list or grid view, icon size, thumbnails and controls are separate settings. Settings backups use `.pcsettings`.

**Harbor Lights** pairs a dark blue-gray background with mint folders and amber check marks. It includes all 61 colors. If your browser displays text, save it as `example.pctheme` in UTF-8. When saving from GitHub, make sure you have the raw JSON instead of an HTML page.

[**Download Harbor Lights**](https://raw.githubusercontent.com/Famicombro/PocketCommander/master/docs/examples/example.pctheme) · [View JSON](examples/example.pctheme)

## Contents

1. [Quick start](#quick-start)
2. [File format](#file-format)
3. [Color reference](#color-reference)
4. [Icons and labels](#icons-and-labels)
5. [Palette checks](#palette-checks)
6. [Troubleshooting](#troubleshooting)

## Quick start

1. Select the theme you want to start from. Open **Settings → Appearance → Theme → Custom themes → Export current theme**. In system mode the export captures the current light or dark variant.
2. Navigate to a writable directory, press **Use this folder**, enter a filename and confirm. The app adds `.pctheme` if omitted.
3. Open a copy in a plain text editor. For a dark starting palette, try setting `name` to `Harbor Test`, `primary` to `#89E5D2`, `cursor` to `#2B4863` and `selection` to `#FFCD7A`. Replace existing values to avoid duplicate keys.
4. Save as `harbor.pctheme` in UTF-8. Check that the editor did not append `.txt`.
5. Return to **Custom themes → Import .pctheme**. Locate the file and choose **Open**. Select **Harbor Test** under **Custom themes** to apply it. For the supplied example select **Harbor Lights**.

The app stores a private copy. Import again after editing the original. A name already used by an imported theme gets a suffix such as ` (2)`, then ` (3)` and so on. **Delete a theme** removes only the private copy. Select a built-in theme to restore familiar colors.

## File format

Use one UTF-8 JSON object, at most 65,536 bytes including whitespace. A leading BOM is accepted. The extension is case-insensitive. Keys are case-sensitive. This standalone file overrides four colors:

```json
{
  "version": 1,
  "name": "Harbor Mini",
  "dark": true,
  "colors": {
    "primary": "#89E5D2",
    "fileIcon": "#C1D5EA",
    "cursor": "#2B4863",
    "selection": "#FFCD7A"
  }
}
```

| Field | Rule |
|---|---|
| `version` | Required. Integer `1` identifies the file format. Neither the string `"1"` nor `1.0` is accepted. |
| `name` | Required. A string of 1–64 UTF-16 code units after trimming surrounding whitespace. Some emoji take two units. ISO control characters, U+2028–2029, U+202A–202E and U+2066–2069 are forbidden. |
| `dark` | Optional. `true` selects the dark base. `false` or omission selects the light base. Use an unquoted Boolean. |
| `colors` | Required. An object, which can be empty `{}`. Each individual color is optional. |

A minimal light theme for testing import:

```json
{"version":1,"name":"First Light","colors":{}}
```

**Colors.** Use strings in `"#RRGGBB"` or `"#AARRGGBB"` form. Each pair of digits from `00` to `FF` represents a component. Optional alpha comes first, followed by red, green and blue. A–F can be uppercase or lowercase. Omitting alpha gives an opaque color. For the same hue, `#FF89E5D2` is opaque, `#8089E5D2` is about 50% opaque and `#0089E5D2` is fully transparent. Putting alpha last produces a different color.

**Missing roles.** The app chooses a standard base using `dark`, derives the Pocket Commander palette from it, then applies explicit overrides. Changing only `primary` leaves omitted `selection` and `toolbarCursor` at their original base values. The previously active theme plays no part. Edit a full export to preserve its details. Export writes every role in `#AARRGGBB` form.

## Color reference

The first 48 keys are Material 3 roles. The tables describe their purpose for components that use them. Some roles, particularly `Fixed` roles, may have no visible effect in this version. The `on…` roles color content on the corresponding fill. The final 13 keys belong to Pocket Commander. Every value comes from Harbor Lights.


### Accents and buttons

| JSON | Purpose and UI element | Example |
|---|---|---|
| `primary` | Main accent, group headings and base color of grid folders | `#89E5D2` |
| `onPrimary` | Label or icon on a filled primary button | `#073832` |
| `primaryContainer` | Primary accent container | `#17524C` |
| `onPrimaryContainer` | Content in a primary container | `#B0FFF0` |
| `inversePrimary` | Primary accent on inverse surfaces | `#07695F` |
| `secondary` | Secondary accent for supporting actions | `#B3C9FC` |
| `onSecondary` | Content on a secondary fill | `#162F55` |
| `secondaryContainer` | Secondary action or state container | `#2C4569` |
| `onSecondaryContainer` | Content in a secondary container | `#D9E7FF` |
| `tertiary` | Third accent for contrasting details | `#FFC482` |
| `onTertiary` | Content on a tertiary fill | `#482904` |
| `tertiaryContainer` | Tertiary container fill | `#644015` |
| `onTertiaryContainer` | Content in a tertiary container | `#FFE3BF` |

### Backgrounds, text and messages

| JSON | Purpose and UI element | Example |
|---|---|---|
| `background` | Workspace background behind panels | `#101923` |
| `onBackground` | Content on the screen background | `#E4EDF7` |
| `surface` | Base surface, full-screen dialogs and icon contrast reference | `#141F2C` |
| `onSurface` | Main surface content and folder fallback color | `#EBF3FD` |
| `surfaceVariant` | Alternative component surface | `#304152` |
| `onSurfaceVariant` | Secondary labels and icons on surfaces | `#B8CADA` |
| `surfaceTint` | Tint for elevated surfaces such as tonal menus | `#89E5D2` |
| `inverseSurface` | Inverse background for a transient message | `#DDE9F5` |
| `inverseOnSurface` | Text on an inverse message | `#192A3A` |
| `error` | Error labels and warning accents | `#FFB4AB` |
| `onError` | Content on a solid error fill | `#630C12` |
| `errorContainer` | Error container fill | `#83232B` |
| `onErrorContainer` | Content in an error container | `#FFDAD5` |
| `outline` | Prominent control outline | `#91A7BC` |
| `outlineVariant` | Subtle component outline | `#44586D` |
| `scrim` | Modal backdrop. Some overlays set their own alpha | `#050C15` |

### Menus, dialogs and surface levels

| JSON | Purpose and UI element | Example |
|---|---|---|
| `surfaceBright` | Bright end of the surface range | `#394958` |
| `surfaceDim` | Dim end of the surface range | `#0E1824` |
| `surfaceContainerLowest` | Lowest container level | `#0A121C` |
| `surfaceContainerLow` | Low container level | `#182534` |
| `surfaceContainer` | Default container fill | `#1D2D3E` |
| `surfaceContainerHigh` | High container level, including the default Material dialog background | `#243648` |
| `surfaceContainerHighest` | Highest container level | `#304457` |

### Fixed Material roles

| JSON | Purpose and UI element | Example |
|---|---|---|
| `primaryFixed` | Fixed primary fill | `#A8F5E6` |
| `primaryFixedDim` | Dim fixed primary fill | `#7EDBCA` |
| `onPrimaryFixed` | Content on both fixed primary fills | `#062C28` |
| `onPrimaryFixedVariant` | Supporting content on fixed primary fills | `#154F49` |
| `secondaryFixed` | Fixed secondary fill | `#D7E5FF` |
| `secondaryFixedDim` | Dim fixed secondary fill | `#AFC7F7` |
| `onSecondaryFixed` | Content on both fixed secondary fills | `#0B2442` |
| `onSecondaryFixedVariant` | Supporting content on fixed secondary fills | `#294565` |
| `tertiaryFixed` | Fixed tertiary fill | `#FFE0BC` |
| `tertiaryFixedDim` | Dim fixed tertiary fill | `#F6BF81` |
| `onTertiaryFixed` | Content on both fixed tertiary fills | `#351D00` |
| `onTertiaryFixedVariant` | Supporting content on fixed tertiary fills | `#603B10` |

### Panels, cursor and selection

| JSON | Purpose and UI element | Example |
|---|---|---|
| `firstPanel` | Panel L1 border and label | `#72CCFF` |
| `secondPanel` | Panel R1 border and label | `#FF8D92` |
| `cursor` | Cursor fill in lists, grids and menus | `#2B4863` |
| `onCursor` | Focused content where recolored. Fallback for a focused folder | `#F4FAFF` |
| `toolbarCursor` | Toolbar focus outline | `#FFD190` |
| `selection` | Check mark on a selected item in multi-select mode | `#FFCD7A` |
| `fileIcon` | List icons and a contribution to grid folder and document colors | `#C1D5EA` |
| `fileName` | Main filename in a list row | `#EFF6FF` |
| `extension` | File extension when styled separately in the list | `#91EADB` |
| `secondaryText` | Secondary row details such as size and date | `#BCD0E4` |
| `divider` | Dividers, including those between groups | `#3A5066` |
| `detectedBackground` | Detected input background in controller setup | `#124A41` |
| `detectedText` | Detected input label in controller setup | `#ACF9DF` |

## Icons and labels

- **List.** `fileIcon` colors standard file and folder icons. `fileName` and `extension` style parts of the name in a file row. Grid labels use a single inherited text color with no separate extension color.
- **Grid folders.** The starting shade blends `primary` toward `fileIcon` by 22%. Set both keys to the same value to control that initial shade precisely. There is no `folderIcon` key.
- **Contrast.** The app compares folder luminance against `surface` or, in focus, `cursor`. Below 3:1 it falls back to `onSurface` or `onCursor` respectively. This threshold selects a color and does not guarantee final contrast with transparency. The back blends 24% toward the background. The top of the front blends 10% toward `surface`. The `..` folder adds a contrasting arrow.
- **Grid files.** Document paper blends `fileIcon` toward `onSurface` by 35% and uses the same contrast check. Paper luminance determines the file symbol color. A loaded thumbnail replaces the icon. A selection check mark takes priority over both.

## Palette checks

1. Start with a light base for a light background or a dark base for a dark one. Tune `surface` with `onSurface` and `background` with `onBackground`. Aim for at least 4.5:1 contrast for small labels. The validator does not test readability.
2. Open both panels. Keep L1 blue and R1 red. Check panel labels and the active border against the background. Limit the palette to a couple of main accents.
3. In the list, mark several files and move the cursor to a neighbor. Check the `selection` mark, name, extension and size both on and off the cursor. The cursor indicates focus while the check mark indicates membership in the selection.
4. In the small grid, check a folder, `..`, a file without a thumbnail and a long label. Open a menu and a dialog. Test translucent cursors over each background. Start with opaque text.

## Troubleshooting

| Symptom | What to check |
|---|---|
| File cannot be selected | Check the extension, read access and storage availability. Choose a writable directory for export. |
| Import rejected | Check UTF-8, size, fields and types. Use double quotes. Remove comments, trailing commas, duplicate keys and text outside the object. The parser limits value depth to 16. |
| One invalid color | Even one recognized key with `null`, a number, `#FFF`, extra spaces or a missing `#` rejects the entire file. Start with the minimal example and add color groups back one at a time. |
| Import succeeded but a color did not change | Select the imported copy. Check case and the role’s purpose. Unknown keys are ignored and disappear on export. Check for the low-contrast folder fallback. |
| The old theme remains after editing | Import again and select the new copy with the suffix. Editing the original file alone does not update the theme. |

**Source reference** · [Format and roles](../app/src/main/java/com/famicombro/pocketcommander/ui/theme/ThemeFile.kt) · [Parser](../app/src/main/java/com/famicombro/pocketcommander/ui/theme/ThemeJson.kt) · [Base palette](../app/src/main/java/com/famicombro/pocketcommander/ui/theme/Theme.kt) · [Theme documents](../app/src/main/java/com/famicombro/pocketcommander/ui/ThemeDocuments.kt) · [Folders](../app/src/main/java/com/famicombro/pocketcommander/ui/FilePanel.kt) · [Documents](../app/src/main/java/com/famicombro/pocketcommander/ui/GridDocumentIcon.kt)
