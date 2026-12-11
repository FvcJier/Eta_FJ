# Eta FJ 发布流程

## GitHub Actions

- `PR Check` 对指向 `main` 的 PR 执行 Lint、单元测试和 Debug 构建。`Lint / Test / Debug Build` 是仓库规则集要求的检查。
- `Eta Build` 对 `main` 执行 Lint 和单元测试。推送 `v*` 标签时还会构建未签名 Release APK，并核对标签与 APK 的 `versionName`。
- 可在 **Actions → Eta Build → Run workflow** 手动验证未签名 Release 构建。

正式签名在本机完成。长期签名容器和口令保存在本地，GitHub Releases 仅接收签名 APK 与 SHA-256 校验文件。

## 构建并在本机签名

在 `app/build.gradle.kts` 更新 `versionName` 和 `versionCode`。版本码格式为 `yyyyMMdd` 加两位当日序号，须大于上一版。合并并通过 CI 后，检出准备打标签的提交，用已配置的 JDK 和 Android SDK 构建。

```powershell
.\gradlew.bat :app:assembleRelease
```

未配置 Gradle 签名时，可使用 Android SDK 的 `apksigner` 和原长期签名容器为生成的 APK 签名。先将签名输出放到预备发布目录，按提示在本机输入口令。再执行 `apksigner verify --print-certs`，确认签名证书 SHA-256 与上一公开版一致。将签名成品命名为 `Eta-v<versionName>.apk`，生成校验文件。

```powershell
$apk = Get-Item -LiteralPath './Eta-vX.Y.Z.apk'
$hash = (Get-FileHash -LiteralPath $apk.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
Set-Content -LiteralPath './SHA256SUMS.txt' -Encoding ascii -Value "$hash  $($apk.Name)"
```

## 在 GitHub 发布

1. 为已构建的提交创建 `v<versionName>` 标签并推送。核对标签指向该提交，等待 `Eta Build` 通过。
2. 在 GitHub Releases 创建草稿，选择该标签，填写发布说明，并上传本机签名 APK 和 `SHA256SUMS.txt`。
3. 确认版本和附件后发布。随后从公开地址下载 APK，复算 SHA-256 并核验签名。
