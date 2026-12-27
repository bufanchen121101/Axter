plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.rikka.tools.refine)
    id("kotlin-parcelize")
}

android {
    namespace = "frb.axeron.manager"
    defaultConfig {
        // [harden] release 默认不可调试。debuggable=true 时 run-as 可直接读应用私有目录
        // (其中含 AI 日钥缓存)，等于把凭证摊开给人看。
        manifestPlaceholders["debuggable"] = "false"
        // 三份冗余 native 库（busybox/adb/rish/axeron 等 .so），显著减小 APK 体积。
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    // 双发行版：main = 正常 AxManager UI 主包；manages = 免 root 独立服务端壳。
    //
    // 为什么要有 manages：axeron_server 进程的 dex/assets 来自安装的 APK，
    // 其 ensureScripts() 会用「自己 APK 内 assets/scripts/functions.sh」覆盖设备上的脚本。
    // 若该 APK 里是旧脚本（无 install_plugin 第 4 参数 RUNTIME 分支），
    // 运行时模块就会被装进 plugins/ 而不是 runtime_plugins/（BUG-7）。
    // manages 用同一份源码构建，因此其 assets 自动携带最新 functions.sh。
    flavorDimensions += "edition"
    productFlavors {
        // 注意：flavor 名不能叫 "main"——AGP 内部会用 flavor+buildType 拼 variant 名，
        // 与保留的 src/main sourceSet 撞车，配置阶段直接报
        // "Multiple entries with same key: main=[] and main=[]"。
        // 故 UI 主包 flavor 命名为 official（applicationId 与产物名均与改造前一致）。
        create("official") {
            dimension = "edition"
            applicationId = "frb.axeron.manager"
        }
        create("manages") {
            dimension = "edition"
            applicationId = "frb.axerond.manages"
            // 覆盖安装：设备上旧 frb.axerond.manages 是 versionCode=14800（1.4.8.r349）。
            // 若沿用全局 versionCode=8，install -r 会报 VERSION_DOWNGRADE，必须卸载。
            // 这里给 manages flavor 单独指定 ≥14800 的 versionCode，实现直接覆盖安装。
            // versionName 与原值保持一致，避免部分厂商对 versionName 降级做额外校验。
            versionCode = 16000
            versionName = "1.4.8.r349"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("frb-project")
            manifestPlaceholders["debuggable"] = "true"
        }
        release {
            signingConfig = signingConfigs.getByName("frb-project")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    applicationVariants.all {
        outputs.all {
            val outputImpl = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            // 双 flavor 的 versionName/versionCode 完全相同（都由根 gradle 统一注入），
            // 若不加后缀，official 与 manages 的 APK 会同名，CI 收集到同一 artifacts/ 目录时互相覆盖。
            // 这里只给「非 official」的 flavor 追加后缀：official 产物名保持原样，不影响既有下载习惯。
            val flavorSuffix = if (!flavorName.isNullOrEmpty() && flavorName != "official") "_${flavorName}" else ""
            outputImpl.outputFileName = "AxManager_v${versionName}_${versionCode}${flavorSuffix}-${buildType.name}.apk"

            val outDir = File(rootDir, "out")
            val mappingPath = File(outDir, "mapping").absolutePath

            assembleProvider.get().doLast {
                // copy mapping.txt kalau minify aktif
                if (buildType.isMinifyEnabled) {
                    copy {
                        from(mappingFileProvider.get())
                        into(mappingPath)
                        rename {
                            "manager-v${versionName}.txt"
                        }
                    }
                }
            }
        }
    }

    buildFeatures {
        aidl = true
        buildConfig = true
        compose = true
    }
}

dependencies {

    implementation(platform(libs.compose.bom))
    androidTestImplementation(platform(libs.compose.bom))
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.destinations.core)
    ksp(libs.compose.destinations.ksp)
    implementation(libs.colorpicker.compose)

    implementation(libs.compose.coil)
    implementation(libs.appiconloader.coil)
    implementation(libs.appiconloader)
    implementation(libs.androidx.documentfile)

    implementation(libs.androidx.webkit)
    implementation(libs.androidx.core.ktx)

    implementation(libs.rikka.compatibility)
    implementation(libs.rikka.parcelablelist)
    implementation(libs.rikka.hidden.compat)
    compileOnly(libs.rikka.hidden.stub)

    implementation(libs.topjohnwu.libsu.core)
    implementation(libs.topjohnwu.libsu.io)

    implementation(libs.gson)
    implementation(libs.markdown)
    implementation(project(":vector-ui"))
    implementation(project(":server"))
    implementation(libs.rikka.refine.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui.graphics)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(project(":aidl"))
    implementation(project(":api"))
    implementation(project(":adb"))
    implementation(project(":shared"))
    implementation(project(":provider"))
    implementation(project(":server-shared"))
    implementation(project(":axerish"))
    implementation(libs.sdp.android)
    implementation(libs.material)
    implementation(libs.mmrl.ui)
    implementation(libs.hiddenapibypass)
    implementation(libs.ansi.library)
    implementation(libs.ansi.library.ktx)

    implementation(libs.sheet.compose.dialogs.core)
    implementation(libs.sheet.compose.dialogs.list)
    implementation(libs.sheet.compose.dialogs.input)
    implementation(libs.haze)
}

// 【构建顺序】assets/scripts/ax_reignite.dex 是 :reignite:assembleRelease 的产物
// （见 reignite/build.gradle.kts 的 doLast：从它自己的 APK 里抽出 classes*.dex 拷进 manager 的 assets）。
// CI 只跑 :manager:assembleOfficialRelease，而 manager 并不依赖 :reignite，
// 于是打进去的一直是仓库里提交的那份旧 dex —— 服务端（Igniter）的所有修改在真机上根本不生效。
// 这里显式建立依赖，保证每次打包前 dex 都由当前源码重新生成。
tasks.matching { it.name.startsWith("preBuild") }.configureEach {
    dependsOn(":reignite:assembleRelease")
}
// 兜底：资源合并（merge*Assets）之前也必须已经生成本次构建的 ax_reignite.dex，
// 否则不同 AGP 版本任务顺序差异会让仓库里的旧 dex 再次被打进包里。
tasks.matching { it.name.contains("Assets") && it.name.startsWith("merge") }.configureEach {
    dependsOn(":reignite:assembleRelease")
}
// 【1.6.0 · 全局安全设置 · 文件层】libsec.so（LD_PRELOAD 禁写拦截）。
// 源码 manager/src/main/cpp/sec/libsec.c → 产物 manager/src/main/assets/security/libsec-<abi>.so
// （随 assets 进 APK，App 侧再部署到 $AXERONDIR/security/lib/libsec.so）。
// 三个 ABI 都用 CI 的 NDK clang 直接编，编译命令与方案实测一致：
//   clang --target=<triple> --sysroot=<ndk>/sysroot -shared -fPIC -O2 -nostdlib -lc
val secLibSource = layout.projectDirectory.file("src/main/cpp/sec/libsec.c").asFile
val secLibOutDir = layout.projectDirectory.dir("src/main/assets/security").asFile
val buildSecLib = tasks.register("buildSecLib") {
    group = "build"
    description = "Compile libsec.so (LD_PRELOAD file-layer write guard) into assets/security"
    inputs.file(secLibSource)
    outputs.dir(secLibOutDir)
    doLast {
        val sdk = System.getenv("ANDROID_HOME")
            ?: System.getenv("ANDROID_SDK_ROOT")
            ?: error("buildSecLib: ANDROID_HOME / ANDROID_SDK_ROOT not set")
        val ndkRoot = File(sdk, "ndk")
        val ndk = ndkRoot.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.lastOrNull()
            ?: error("buildSecLib: NDK not found under $ndkRoot")
        val prebuilt = File(ndk, "toolchains/llvm/prebuilt")
            .listFiles()?.firstOrNull { it.isDirectory }
            ?: error("buildSecLib: NDK llvm prebuilt not found under $ndk")
        val clang = File(prebuilt, "bin/clang")
        if (!clang.isFile) error("buildSecLib: clang not found: $clang")
        val sysroot = File(prebuilt, "sysroot")
        val targets = linkedMapOf(
            "arm64-v8a" to "aarch64-linux-android28",
            "armeabi-v7a" to "armv7a-linux-androideabi28",
            "x86_64" to "x86_64-linux-android28"
        )
        secLibOutDir.mkdirs()
        for ((abi, triple) in targets) {
            val out = File(secLibOutDir, "libsec-$abi.so")
            val cmd = listOf(
                clang.absolutePath,
                "--target=$triple",
                "--sysroot=${sysroot.absolutePath}",
                "-shared", "-fPIC", "-O2", "-nostdlib", "-lc",
                // 【v5.8】API28 默认 emulated TLS（要 __emutls_get_address），-nostdlib 不链 compiler-rt
                // → 未解析符号 + BIND_NOW = linker 拒绝加载整个 .so。显式关掉，并用下面的 nm 检查兜底。
                "-fno-emulated-tls",
                "-o", out.absolutePath,
                secLibSource.absolutePath
            )
            val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val log = proc.inputStream.bufferedReader().use { it.readText() }
            val rc = proc.waitFor()
            if (rc != 0) error("buildSecLib: $abi compile failed (rc=$rc):\n$log")
            if (!out.isFile || out.length() == 0L) error("buildSecLib: $abi output empty")
            // 【v5.8】构建期检查：未定义符号里出现 __emutls_get_address 就失败（坏库会让带
            // LD_PRELOAD 的 sh 全部起不来，宁可构建失败也不能发出去）。
            val nm = File(prebuilt, "bin/llvm-nm")
            if (nm.isFile) {
                val nmProc = ProcessBuilder(nm.absolutePath, "-u", out.absolutePath)
                    .redirectErrorStream(true).start()
                val nmOut = nmProc.inputStream.bufferedReader().use { it.readText() }
                nmProc.waitFor()
                if (nmOut.contains("__emutls_get_address")) {
                    error("buildSecLib: $abi has unresolved __emutls_get_address (emulated TLS):\n$nmOut")
                }
            }
            println("buildSecLib: $abi -> ${out.name} (${out.length()} bytes)")
        }
    }
}
tasks.matching { it.name.startsWith("preBuild") }.configureEach { dependsOn(buildSecLib) }
tasks.matching { it.name.contains("Assets") && it.name.startsWith("merge") }.configureEach {
    dependsOn(buildSecLib)
}