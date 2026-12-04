# 第一次交给 Codex 的任务

将以下内容作为 Codex 在 Harness 文件包应用后的第一条任务。

---

请先阅读：

1. `AGENTS.md`
2. `docs/engineering/AI_HARNESS.md`
3. `docs/engineering/RULER_TOOLCHAIN.md`
4. `docs/implementation/plan.md`
5. `.ruler/AGENTS.md`

本次任务只验证 Harness 初始化，不实现 PebbleLog Android 产品代码。

## 目标

确认 Ruler 规则、Codex Skills 和 Git 提交约定已正确落地。

## 工作步骤

1. 检查 `git status --short`，记录当前已有修改，不要覆盖或暂存无关文件。
2. 检查 Node.js 和 Ruler 版本。
3. 检查 `.ruler/ruler.toml` 是否只启用 Codex、是否启用 Skills、是否关闭 Ruler 自动 Git Ignore 管理。
4. 检查根目录 `AGENTS.md` 是否由 Ruler 生成。
5. 检查 `.agents/skills/` 是否包含四个 Skill：
   - `implement-slice`
   - `verify-android`
   - `architecture-sync`
   - `prepare-commit`
6. 比较 `.ruler/skills/` 源文件与 `.agents/skills/` 生成文件。
7. 检查生成的 `AGENTS.md` 是否只包含常驻规则，没有意外包含所有 Skill 的完整正文。
8. 运行一次 Ruler dry-run；不要擅自执行实际应用，除非生成文件缺失且用户已授权修复。
9. 检查 `docs/architecture/current.md` 是否明确标记为 Not Implemented。
10. 检查本包没有创建 Android 模块，也没有虚构 Gradle 测试结果。

## 输出

请报告：

- 环境检查结果。
- Ruler 版本。
- AGENTS.md 生成情况。
- 四个 Skills 的发现情况。
- 规则/Skills 源文件与生成文件是否一致。
- Git 状态。
- 发现的问题和建议。
- H0 是否满足验收标准。

## 严格限制

- 不创建 Android Library、Sample、JNI 或 CMake 工程。
- 不修改 PebbleLog 产品 PRD。
- 不创建产品代码。
- 不执行 `git add`、`git commit`、`git push`。
- 不声称未执行的测试通过。
- 如果发现 Ruler 生成行为与预期不符，先报告，不要自行重构规则目录。
