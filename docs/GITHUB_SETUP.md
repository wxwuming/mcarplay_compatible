# Pull requests and manual APK releases / PR 与手动发布

[English README](../README.md) | [中文说明](../README.zh-CN.md)

## Contribute / 提交改动

The maintenance repository is [wxwuming/mcarplay_compatible](https://github.com/wxwuming/mcarplay_compatible).
Its `main` branch requires pull requests, including for administrators. Push a topic branch to `origin`,
run the [local checks](../README.md#build-locally), then open a PR targeting `main` and use **Squash and merge**.
Include the test results in the PR. There are no GitHub Actions workflows for builds, tests or releases.

维护仓库为 [wxwuming/mcarplay_compatible](https://github.com/wxwuming/mcarplay_compatible)。
`main` 仅接受 PR，管理员也不能直接推送。请将工作分支推送到 `origin`，执行[本地检查](../README.zh-CN.md#本地构建)，
在 PR 中写明测试结果，目标选 `main`，使用 **Squash and merge**。仓库不再通过 GitHub Actions 构建、测试或发版。

```bash
git remote -v
git switch -c codex/my-change origin/main
# Commit changes locally / 在本地完成提交
git push -u origin codex/my-change
```

Optional: add [wangxso/mcarplay](https://github.com/wangxso/mcarplay) as `upstream` once to compare changes.
Fetch without importing upstream release tags. Keep the original [license](../LICENSE) and [notice](../NOTICE).

如需对照[原项目](https://github.com/wangxso/mcarplay)，可以添加一次 `upstream`，只拉取代码，不导入发行标签。
保留原始[许可证](../LICENSE)与[来源声明](../NOTICE)。

```bash
git remote add --no-tags upstream https://github.com/wangxso/mcarplay.git
git fetch upstream
```

## Build a signed APK / 本地签名构建

Use the same release key for every update. Keep it outside the repository and back it up.
Configure the ignored `keystore.properties` using [the template](../keystore.properties.example), or set
`MCARPLAY_KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` in the local environment.
Never commit or upload the key or passwords. A different signing certificate prevents in-place upgrades.

后续版本沿用同一正式签名密钥，保存在仓库外并备份。按[模板](../keystore.properties.example)配置被忽略的
`keystore.properties`，或在本地设置上述四个环境变量。不要提交或上传密钥和密码。签名证书不同的安装包不能覆盖升级。

Before merging the release PR, set `appVersionName` in `app/build.gradle.kts`, add the exact tag entry with validation
and a compare link in [CHANGELOG.md](../CHANGELOG.md), and record [device evidence](CARWITH-ENTRY-FINDINGS.md).
Build from the resulting `main` commit. Replace the example below with a new, unused tag matching the base version:
`vX.Y.Z` for stable or `vX.Y.Z-test.N` for a prerelease. Do not pass `mcarplay.buildNumber` for public releases.

发版 PR 中先修改 `app/build.gradle.kts` 的 `appVersionName`，在 [CHANGELOG.md](../CHANGELOG.md) 添加精确标签、验证结果与比较链接，
并记录[设备证据](CARWITH-ENTRY-FINDINGS.md)。从合并后的 `main` 提交构建。将示例替换为与基础版本匹配且未使用的标签：
正式版 `vX.Y.Z`，预发布版 `vX.Y.Z-test.N`。公开发行包不传 `mcarplay.buildNumber`。

```bash
tag=v0.1.9-test.1
python tools/release_notes.py --tag "$tag" --output release-notes.md
./gradlew -Pmcarplay.requireReleaseSigning=true -Pmcarplay.releaseTag="$tag" \
  :app:lintStandardRelease :app:assembleStandardRelease
```

## Publish / 手动发布

1. Verify the APK in `app/build/outputs/apk/standard/release/` with `apksigner verify --verbose --print-certs`.
   Check the signing certificate. Rename the APK to `mcarplay-<base>.apk` (no `-test.N` suffix).
2. Generate `SHA256SUMS.txt` for the renamed APK, e.g. `sha256sum mcarplay-0.1.9.apk > SHA256SUMS.txt`.
3. On [Releases](https://github.com/wxwuming/mcarplay_compatible/releases), draft a new release using the exact tag
   and commit built above. Paste the generated notes, attach the APK and checksum file, mark test releases as
   **pre-release**, and publish. A Git tag alone does not publish an update. See [updater checks](UPDATES.md).

1. 对 `app/build/outputs/apk/standard/release/` 下的 APK 执行 `apksigner verify --verbose --print-certs`，
   核对签名证书，再将 APK 改名为 `mcarplay-<基础版本>.apk`，不含 `-test.N` 后缀。
2. 按上面的示例对改名后的 APK 生成 `SHA256SUMS.txt`。
3. 在[本仓库 Releases](https://github.com/wxwuming/mcarplay_compatible/releases) 新建发行版，选择与构建一致的标签和提交，
   填入生成的说明，上传 APK 和校验文件。测试版勾选 **pre-release**，检查后发布。只推标签不会发布更新。
   详见[更新器校验规则](UPDATES.md)。
