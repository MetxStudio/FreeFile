plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.kapt")
}

android {
    namespace = "com.freefile"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.freefile"
        minSdk = 24
        targetSdk = 33
        versionCode = 3
        versionName = "FreeFile X2-r1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            pickFirsts += "org/bouncycastle/**"
        }
    }
}

// jsch 与 pdfbox 各自带入不同的 BouncyCastle 变体（jdk15to18 / jdk18on），
// 统一保留 jdk18on，避免 duplicate class 与重复资源。
configurations.all {
    exclude(group = "org.bouncycastle", module = "bcprov-jdk15to18")
    exclude(group = "org.bouncycastle", module = "bcpkix-jdk15to18")
    exclude(group = "org.bouncycastle", module = "bcutil-jdk15to18")
    exclude(group = "org.bouncycastle", module = "bcprov-jdk15on")
    exclude(group = "org.bouncycastle", module = "bcpkix-jdk15on")
    exclude(group = "org.bouncycastle", module = "bcutil-jdk15on")
    resolutionStrategy {
        force("org.bouncycastle:bcprov-jdk18on:1.75")
        force("org.bouncycastle:bcpkix-jdk18on:1.75")
        force("org.bouncycastle:bcutil-jdk18on:1.75")
    }
}

dependencies {
    // Kotlin Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // AndroidX Core & Lifecycle
    implementation("androidx.core:core-ktx:1.9.0")
    implementation("androidx.appcompat:appcompat:1.6.1")   // per-app language（设置-语言切换）
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.6.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.6.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.6.2")
    implementation("androidx.activity:activity-compose:1.7.2")

    // Jetpack Compose
    implementation(platform("androidx.compose:compose-bom:2024.02.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended") {
        // 固定到已缓存的 1.4.0（图标 API 跨版本稳定），避免下载 1.6.x 超时
        version { strictly("1.4.0") }
    }

    // Navigation (标签页/侧边栏路由)
    implementation("androidx.navigation:navigation-compose:2.6.0")

    // DataStore (设置/权限模式持久化)
    implementation("androidx.datastore:datastore-preferences:1.0.0")

    // DocumentFile (SAF 兜底模式)
    implementation("androidx.documentfile:documentfile:1.0.1")

    // Room 数据库（标签会话/书签/历史/回收站/最近）
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    kapt("androidx.room:room-compiler:2.6.1")

    // Shizuku（高权限 shell，Root 不可用时的替代方案）
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // 压缩/解压外部库（Sprint 3）
    implementation("net.lingala.zip4j:zip4j:2.11.5")               // ZIP(含加密)
    implementation("org.apache.commons:commons-compress:1.24.0")   // TAR/GZIP/XZ/BZIP2/7Z
    implementation("org.tukaani:xz:1.9")                            // XZ 编解码
    implementation("com.github.junrar:junrar:7.5.5")                // RAR 解压

    // ==================== Sprint 5：网络与终端 ====================
    implementation("com.squareup.okhttp3:okhttp:4.12.0")           // HTTP 客户端（WebDAV/S3/快传）
    implementation("com.squareup.okhttp3:okhttp-sse:4.12.0")       // SSE 流式（文件管理 Agent 接 LLM）
    implementation("commons-net:commons-net:3.10.0")               // FTP 协议
    implementation("com.hierynomus:smbj:0.13.0")                   // SMB2/3 协议
    implementation("org.slf4j:slf4j-android:1.7.36")               // smbj 日志绑定
    implementation("org.nanohttpd:nanohttpd:2.3.1")                // 局域网快传 HTTP 服务
    implementation("org.jmdns:jmdns:3.5.9")                        // mDNS 设备发现
    implementation("org.luaj:luaj-jse:3.0.1")                      // Lua 脚本引擎（纯 Java）
    // Termux 终端模拟器（真 PTY + VT100；预编译 AAR，无需本地 NDK）
    implementation("com.github.termux.termux-app:terminal-emulator:v0.118.0")
    implementation("com.github.termux.termux-app:terminal-view:v0.118.0")

    testImplementation("junit:junit:4.13.2")
    // 本地 JVM 单测使用真实 org.json（android.jar 内为 stub）
    testImplementation("org.json:json:20231013")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.3")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.02.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    //richeditor（富文本编辑器）
    // 注：1.0.0-rc14 需 Kotlin 2.3.21 + Compose 1.10 + AGP 8.6，与本项目不兼容；
    // 1.0.0-rc05 适配 Kotlin 1.9.24 + Compose 1.6.10，API 一致。
    implementation("com.mohamedrejeb.richeditor:richeditor-compose:1.0.0-rc05")

    // ==================== 媒体查看器（MVP） ====================
    implementation("io.coil-kt:coil-compose:2.5.0")                       // 图片加载（含 GIF/WebP）
    implementation("io.coil-kt:coil-video:2.5.0")                         // 视频首帧缩略图
    // PDF 查看器（jitpack）；Jetifier 自动将其旧 support-v4 依赖重定向到 androidx
    implementation("com.github.barteksc:AndroidPdfViewer:2.0.2")
    implementation("io.coil-kt:coil-gif:2.5.0")                           // GIF/WebP 动图解码器
    implementation("androidx.exifinterface:exifinterface:1.3.7")          // 图片 EXIF 信息读取
    implementation("com.davemorrissey.labs:subsampling-scale-image-view-androidx:3.10.0") // 长图分块解码
    implementation("androidx.media3:media3-exoplayer:1.2.1")             // 音视频播放核心
    implementation("androidx.media3:media3-ui:1.2.1")                    // PlayerView 控件（含轨道选择对话框）
    implementation("androidx.media3:media3-common:1.2.1")
    implementation("androidx.media3:media3-session:1.2.1")               // 音频后台播放 MediaSessionService

    // ==================== W1：模块成熟化所需外部能力 ====================
    // 代码编辑器内核（LGPL-2.1，许可证见 thirdparty/w1/sora-editor-main/LICENSE）
    implementation("io.github.Rosemoe.sora-editor:editor:0.23.4")
    implementation("io.github.Rosemoe.sora-editor:language-textmate:0.23.4")
    // PDF 大纲/书签/文本搜索（Apache-2.0）
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // 字符编码探测：GBK/UTF-16/Big5 等（MPL）
    implementation("com.github.albfernandez:juniversalchardet:2.5.0")
    // SFTP（BSD）
    implementation("com.github.mwiede:jsch:0.2.17")
    // LZ4 / ZSTD 编解码（commons-compress 的 LZ4/Zstd 流依赖这两个 codec）
    implementation("org.lz4:lz4-java:1.8.0")
    implementation("com.github.luben:zstd-jni:1.5.5-11")
    implementation("io.airlift:aircompressor:0.27")
    // 二维码（局域网快传，Apache-2.0）
    implementation("com.google.zxing:core:3.5.3")
}