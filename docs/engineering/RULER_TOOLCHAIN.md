# Ruler Toolchain

## Pinned version

- Package: `@intellectronica/ruler`
- Version: `0.3.46`
- Checked: 2026-12-04
- Node.js requirement from the Ruler project:
  - `^20.19.0`
  - `^22.12.0`
  - `>=23`

The project pins the Ruler version in `scripts/apply-ruler.ps1` to avoid unexpected changes in generated Codex guidance and Skills propagation.

## Commands

Preview:

```powershell
.\scripts\apply-ruler.ps1
```

Apply:

```powershell
.\scripts\apply-ruler.ps1 -Apply
```

Equivalent direct command:

```powershell
npx --yes @intellectronica/ruler@0.3.46 apply --agents codex --no-mcp --no-gitignore
```

## Generated files

- `AGENTS.md`
- `.agents/skills/`

项目约定将上述生成文件与 `.ruler/` 下的源文件一并纳入 Git，供新克隆和工作树使用。H0 初验时的提交 `2dfa62b` 仅包含根 `README.md`。[H0 验收报告](H0_ACCEPTANCE.md)

运行 `git ls-files -- AGENTS.md .agents/skills/` 可查看当前索引中的生成文件。运行 `git ls-tree -r --name-only HEAD -- AGENTS.md .agents/skills/` 可查看当前提交中包含的生成文件。

## Upgrade policy

Do not float to `latest` in scripts or CI.

To upgrade:

1. Review Ruler release notes and compatibility.
2. Update the pinned version.
3. Run dry-run.
4. Apply and inspect all generated files.
5. Verify all four Skills are present and valid.
6. Run apply again and inspect for idempotence.
7. Review generated diffs.
8. Update this document and commit the toolchain change separately.

Ruler Skills propagation is experimental. Treat an upgrade as a behavior change requiring verification.
