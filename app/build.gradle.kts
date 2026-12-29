import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// التوقيع: متغيّرات البيئة أولًا (CI) ثم ملف keystore.properties المحلي. لا تكتب كلمة مرور هنا.
val keystoreProperties = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.isFile }?.reader(Charsets.UTF_8)?.use { load(it) }
}
fun signingValue(env: String, key: String): String? =
    System.getenv(env)?.takeIf { it.isNotBlank() } ?: keystoreProperties.getProperty(key)

val releaseStoreFile = signingValue("ANDROID_KEYSTORE_FILE", "storeFile")

android {
    namespace = "com.khaled.dalw"
    // مكتبات Compose الحالية تشترط 37.1 فأعلى للترجمة. هذا لا يغيّر سلوك التطبيق، بخلاف targetSdk.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.khaled.dalw"
        minSdk = 26
        // عمدًا 34: ابتداءً من 35 يوقف أندرويد خدمة نقل البيانات بعد 6 ساعات، وتنزيل كبير على شبكة بطيئة يتجاوزها.
        targetSdk = 34
        versionCode = 13
        versionName = "1.5.5"
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile)
                storePassword = signingValue("ANDROID_KEYSTORE_PASSWORD", "storePassword")
                keyAlias = signingValue("ANDROID_KEY_ALIAS", "keyAlias")
                keyPassword = signingValue("ANDROID_KEY_PASSWORD", "keyPassword") ?: storePassword
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            // لاحقة تسمح بتثبيت نسخة التجربة بجانب النسخة المنشورة دون لمس بياناتها.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        generateLocaleConfig = true
    }

    // بايثون وffmpeg برامج تُشغَّل من مجلد المكتبات، فيجب أن تُفك على القرص عند التثبيت.
    packaging {
        jniLibs { useLegacyPackaging = true }
        resources { excludes += setOf("META-INF/*.kotlin_module", "META-INF/LICENSE*", "META-INF/NOTICE*") }
    }

    // ملف لكل معمارية: جمعها يضاعف الحجم ثلاث مرات بلا فائدة للمستخدم.
    splits {
        abi {
            isEnable = true
            reset()
            include(*(providers.gradleProperty("abis").getOrElse("arm64-v8a,armeabi-v7a")).split(',').toTypedArray())
            isUniversalApk = false
        }
    }

    // كتلة مشفّرة لا يقرؤها إلا Google Play، وتكسر البناء القابل للتكرار في F-Droid.
    dependenciesInfo {
        includeInApk = false
    }

    lint {
        abortOnError = true
        // تنبيهات «يوجد إصدار أحدث» قرار ترقية لا خطأ في الكود.
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable", "OldTargetApi", "ExpiredTargetSdkVersion")
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.okhttp)
    implementation(libs.coil.video)
    // فك ضغط بايثون المرفق. بايثون وffmpeg نفسهما في jniLibs (انظر scripts/).
    implementation(libs.xz)
    // ضغط الفيديو بمُرمِّز الهاتف نفسه.
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.media3.common)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.mockwebserver)
}
