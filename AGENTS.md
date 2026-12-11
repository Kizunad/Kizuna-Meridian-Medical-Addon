# 仓库协作约定

- 本仓是 Minecraft Java 版 26.2 的外治附属（模组 ID `meridian_medical`）：布条、绷带、金疮药加快身体部位的自然回血，夹板把归零的肢体拉回，只给自己用。给他人治疗留给行医附属。
- 外治只经已有的公开入口落到身体上：`HealingTreatments`（自然回血的部位倍数、伤势档下限）、`BodyCommand` 的 heal_body / damage_body、Vanilla-Damage 的伤害观察器。不新增受信入口，不绕过 Human 直接改 HP。
- 服务端是唯一结算方：读条、扣物品、记状态都在服务端；客户端只画读条和播动作、声音。读条起止由服务端同步，客户端的 `use` 只返回 CONSUME。
- Meridian 各附属按完整装配运行；不得添加缺少必需附属时的替代路径、降级或可选依赖判断。
- 数值只在 `meridian-medical.toml`；旧文件缺键时按随包默认补上、写回并记日志；拼错的键、类型不对、越界的值拒绝启动，不静默取默认。
- 简体中文沟通、文档与函数内意图注释；公开标识符用英文。代码按读取、校验、计算、请求、结果展开。不写长三元、不写裸 true/false 实参、不写魔法数字、不写链式 builder；注释写意图，不写「本批次」。
- 玩家可见的叙述文字由 Gemini 起草：代码里只放翻译键和占位文字。
- 文档唯一编辑源为 `docs/wiki/`，README 仅作入口。交付执行 GameTest、客户端录像、`git diff --check`。
- 未获授权不提交、推送或远端建仓。许可为 PolyForm Noncommercial 1.0.0，保留第三方许可。

## 构建和测试

构建、测试一律走工作区的 `kz`（`~/Code/Kizuna-remote-session/scripts/kz`），不直接运行 `./gradlew`。细则以 `~/Code/Kizuna-remote-session/handoff/codex-worker-rules.md` 为准。

- 单测、构建和服务端 GameTest：`kz test ~/Code/<本仓的 worktree>`，定向用 `-PgametestFilter`
- 要带上别的仓的 worktree：每个加一次 `--with ~/Code/<那个仓的 worktree>`
- 客户端测试：`kz client ~/Code/<本仓的 worktree>` 列出，`kz client ~/Code/<本仓的 worktree> <项>` 跑一项
- 不提交、不推送；在 `~/Code/wt-*` 里改别的仓，不改主目录。
