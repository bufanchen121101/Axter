plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.rikka.tools.refine)
}

android {
    namespace = "frb.axeron.reignite"

    defaultConfig {
        applicationId = "frb.axeron.reignite"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            multiDexEnabled = false
        }
    }

    applicationVariants.all {
        outputs.all {
            val outDir = File(rootDir, "out")
            val mappingPath = File(outDir, "mapping").absolutePath
            val dexPath = "${rootProject.project(":manager").projectDir}/src/main/assets/scripts"


            assembleProvider.get().doLast {
                // copy mapping.txt kalau minify aktif
                if (buildType.isMinifyEnabled) {
                    copy {
                        from(mappingFileProvider.get())
                        into(mappingPath)
                        rename {
                            "reignite-v${versionName}.txt"
                        }
                    }
                }

                // extract classes*.dex dari APK
                // 【多 dex 兜底】原来用 `.singleFile`：出现 classes2.dex 时直接抛异常，构建链不健壮。
                // 现在取全部 classes*.dex，多个时用最新那份；空则明确报错。
                val dexFiles = zipTree(file(outputFile))
                    .matching { include("classes*.dex") }
                    .files
                require(dexFiles.isNotEmpty()) { "no classes*.dex in ${file(outputFile)}" }
                val newestDex = dexFiles.maxByOrNull { it.lastModified() }!!
                copy {
                    from(newestDex)
                    into(dexPath)
                    rename {
                        "ax_reignite.dex"
                    }
                }
            }
        }
    }
}

dependencies {
    implementation(libs.rikka.hidden.compat)
    compileOnly(libs.rikka.hidden.stub)
}