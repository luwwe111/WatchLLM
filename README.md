# WatchLLM

在一块 **32 位 ARM 的 Wear OS 手表**上离线跑 GGUF 小模型的极简 Android 壳。

不联网、不申请存储权限、不写 JNI、不起 HTTP 服务：App 用 `ProcessBuilder` 直接拉起打包进 APK 的 `llama-cli`（`libllama-cli.so`），把生成的正文刷到圆屏界面上。模型放在 App 私有目录，拔掉 USB 也能用。

---

## 实测环境

| 项 | 值 |
|---|---|
| 设备 | Wear OS 手表，约 1GB 可用内存，`armeabi-v7a`（32 位 ARM） |
| 系统 | Android 11 / API 30 附近，SELinux Enforcing |
| 二进制 | 自行用 NDK 交叉编译的 llama.cpp `llama-cli` |
| 模型 | Qwen2.5-0.5B-Instruct `Q4_K_M`，约 400MB |
| 参数 | `-c 128 -t 2 -n 64`，单轮 completion，无对话记忆 |
| 速度 | 约 2–4 t/s（视模型与负载而定） |

它是**单轮裸 completion 外壳**，不是聊天助手：不记上一句、没有多轮上下文、没有流式 UI。

---

## 目录结构

```
app/src/main/
├── java/com/example/watchllm/MainActivity.java   # 全部逻辑：自检、起进程、过滤日志、刷正文
├── res/layout/activity_main.xml                  # ScrollView 占满圆屏 + 底部输入行
└── jniLibs/armeabi-v7a/                          # 预编译 native 产物（见下）
    ├── libllama-cli.so                            # 主程序，由 llama-cli 改名
    ├── libllama.so
    ├── libggml.so
    ├── libggml-base.so
    └── libggml-cpu.so
```

`model.gguf` **不在仓库里**，也不在 APK 里，由使用者自己推送到设备。

---

## 构建

### 1. native 二进制（已预编译，通常可跳过）

`jniLibs/armeabi-v7a/` 下的 `.so` 由 llama.cpp 用 Android NDK 交叉编译而来，配置大致如下（Windows + Android Studio 自带 CMake/NDK）：

```bat
set NDK=%LOCALAPPDATA%\Android\Sdk\ndk\<版本>
set CMAKE=%LOCALAPPDATA%\Android\Sdk\cmake\<版本>\bin\cmake.exe

"%CMAKE%" -B build-arm -G "Unix Makefiles" ^
  -DCMAKE_TOOLCHAIN_FILE=%NDK%\build\cmake\android.toolchain.cmake ^
  -DANDROID_ABI=armeabi-v7a ^
  -DANDROID_PLATFORM=android-24 ^
  -DCMAKE_BUILD_TYPE=Release ^
  -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF -DGGML_NATIVE=OFF ^
  -DBUILD_SHARED_LIBS=ON ^
  -DCMAKE_MAKE_PROGRAM=%NDK%\prebuilt\windows-x86_64\bin\make.exe

"%CMAKE%" --build build-arm -j8
```

把 `build-arm` 下**同一批** `.so` 全部拷进 `jniLibs/armeabi-v7a/`，再把 `build-arm/bin/llama-cli` 改名为 `libllama-cli.so`。

> ⚠️ 主程序和依赖库必须来自**同一次编译**。混用新旧 `.so` 会报
> `CANNOT LINK EXECUTABLE / cannot locate symbol "llama_new_context_with_model"`。

### 2. 编译 APK

用 **Android Studio** 打开本目录 → `Build → Build Bundle(s) / APK(s) → Build APK(s)`。

> 本仓库**不含 Gradle Wrapper**，请直接用 Android Studio 打开并 Sync；
> 需要命令行构建的话，自行补 `gradlew` / `gradlew.bat` / `gradle/wrapper/*` 四件套。

### 3. 推送模型

模型请自行从模型仓库下载（例如 `Qwen/Qwen2.5-0.5B-Instruct-GGUF` 的 `q4_k_m` 单文件），改名为 `model.gguf`。**不要**直接 `adb push` 到外部存储目录，走中转 + `run-as` 写私有目录，属主才正确：

```bat
adb push model.gguf /data/local/tmp/model.gguf
adb shell "run-as com.example.watchllm sh -c 'cat /data/local/tmp/model.gguf > files/model.gguf'"
adb shell "run-as com.example.watchllm ls -lh files/"
adb shell rm -f /data/local/tmp/model.gguf
```

### 4. 安装

```bat
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am force-stop com.example.watchllm
adb shell am start -n com.example.watchllm/.MainActivity
```

⚠️ 更新时**只能 `install -r`，不要 `adb uninstall`** —— 模型存在 `/data/data/com.example.watchllm/files/`，卸载会一起删掉。

---

## 使用

启动后屏上显示「就绪。输入一句话，点发送。」，点输入框打字 → 发送 → 等几秒看正文。

- 输出区已做日志过滤，只显示正文；加载日志、`llm_load_*`、`sampling`、计时行都不会刷屏
- 用 ChatML 模板拼 `-p`，让模型直接以助手身份回答
- 问句尽量短；`-c 128` 上下文很小，长材料 / 多轮追问记不住
- 想让回答长一点，改 `MainActivity.java` 里 `cmd.add("-n")` 的值

### 已知限制

- **仅 `armeabi-v7a`**。64 位设备需要另编 `arm64-v8a` 一套 `.so`
- 约 1GB 内存的设备上，`-c` 别超过 128~256，更大容易 OOM
- 不带 server 的 `llama-cli` 才能在这类 Enforcing SELinux 的 `untrusted_app` 域里跑；带内嵌 server 的构建会触发 `avc: denied { ioctl } ... fifo_file` 后 `SIGABRT`
- `pb.directory(getFilesDir())` 必须保留：工作目录只读时 llama.cpp 写不了 `main.log`，会把全部日志降级到 stderr 刷屏
- `LD_LIBRARY_PATH` 指向 `nativeLibraryDir`，删掉即 `CANNOT LINK EXECUTABLE`
- 换 instruct / chat 版 GGUF 效果远好于 base 小模型；base 模型对中文裸 prompt 常直接吐 EOS

---

## 二进制分发说明

`jniLibs/armeabi-v7a/*.so` 随仓库分发，方便直接出包。若不想在 Git 里放二进制：

1. 把 `app/src/main/jniLibs/armeabi-v7a/*.so` 加进 `.gitignore`
2. 把整套 `.so` 打成 zip 传到 GitHub **Release 附件**
3. 在 README 里写明下载后解压到 `jniLibs/armeabi-v7a/`

单个文件 >50MB 会被 GitHub 警告、>100MB 会被拒绝；大文件一律走 Release 或 Git LFS。**模型文件任何时候都不要上传**（体积与许可双重原因）。

---

## 许可与致谢

- 本仓库的 App 代码：MIT，见 [LICENSE](LICENSE)
- native 二进制编译自 [ggml-org/llama.cpp](https://github.com/ggml-org/llama.cpp)，MIT 许可；分发时请一并保留其 LICENSE
- 模型权重版权归各自持有者（Qwen 系列为通义千问团队），**本仓库不分发任何模型文件**，请自行按对应模型许可获取
- 本项目仅为个人折腾记录，不是通用库；不提供预编译 APK、不提供模型、不承诺在其它设备上可用

---

## 免责声明

在手表上跑 LLM 属于实验性玩法。设备发热、耗电、卡顿属正常现象；模型输出仅供参考，不构成任何医疗、法律或金融建议。
## Third-party notices
The prebuilt `*.so` under `app/src/main/jniLibs/` are compiled from
[ggml-org/llama.cpp](https://github.com/ggml-org/llama.cpp) (MIT License).
See `third_party/llama.cpp-LICENSE`.