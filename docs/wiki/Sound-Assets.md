# 声音与图标素材

## 声音

全部指向原版声音事件，本仓不带音频文件，没有第三方音频许可要求（原版声音随游戏分发，不再分发）。

| 事件 | 指向 | 何时播 | 音量 / 音高 |
|---|---|---|---|
| `remedy.tear` | 原版 `entity.sheep.shear` | 布条、绷带读条开始 | 0.6 / 1.4 |
| `remedy.wrap` | 原版 `item.armor.equip_leather` | 读条 0.5 s 起每 0.75 s 一下 | 0.45 / 1.25 |
| `remedy.salve` | 原版 `block.honey_block.slide` | 金疮药读条开始 | 0.6 / 1.3 |
| `remedy.splint` | 原版 `block.bamboo_wood.place` | 夹板读满上好那一下 | 0.8 / 1.1 |
| `remedy.bone_set` | 原版 `block.bone_block.break` | 夹板上好、接骨期满、重击打回 | 0.7 / 1.5 |

夹板读条开始也播 `remedy.wrap`。

## 图标

| 文件 | 来源 | 许可 |
|---|---|---|
| `textures/item/*.png`（4 张）、`textures/item/guide/*.png`、`icon.png` | CPA（`gpt-image-2.5-sunburst`）按 `handoff/i5-c4-c8-work/medical-icons/prompts/` 的提示词生成，参考货币附属两张物品图的画风；`make_textures.py` 缩成透明 32×32 并加图鉴框 | 随本仓许可（PolyForm Noncommercial 1.0.0） |

## 动作

五段玩家动作（缠腿、缠臂、缠躯干、腿夹板、臂夹板，含 `_robed`）在 Players-Animation 的 `medical` 分组，由 MotionBricks 流程做出，门禁、规格见该仓 `docs/animation-specs/PROGRESS-medical.md`。这些是程序做的第一版，之后可由 Gemini 的版本替换，id 不变即可。
