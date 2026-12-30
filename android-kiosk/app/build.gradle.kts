import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Kişisel varsayılanlar repo dışındaki ozel/.env dosyasından okunur (örnek: .env.example); dosya yoksa örnek değerler kullanılır.
val privateProps = Properties().apply {
    val file = rootProject.file("../../../ozel/.env")
    if (file.isFile) file.reader(Charsets.UTF_8).use { load(it) }
}
fun privateValue(key: String, example: String): String = privateProps.getProperty(key, example).trim()

android {
    namespace = "com.vision.kiosk"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.vision.kiosk"
        minSdk = 26
        targetSdk = 34
        versionCode = 350
        versionName = "2.15.0"
        fun text(name: String, value: String) = buildConfigField("String", name, "\"$value\"")
        val homelabHost = privateValue("homelabHost", "192.168.1.10")
        text("DEFAULT_AI_BASE_URL", "http://$homelabHost:8080")
        text("DEFAULT_HERMES_WEB_URL", "http://$homelabHost:9119")
        text("DEFAULT_APP_HOST", privateValue("appHost", "192.168.1.20"))
        text("DEFAULT_CITY", privateValue("city", "Ankara"))
        buildConfigField("double", "DEFAULT_LATITUDE", privateValue("latitude", "39.9334"))
        buildConfigField("double", "DEFAULT_LONGITUDE", privateValue("longitude", "32.8597"))
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/agentAssets"))

    buildFeatures {
        viewBinding = true
        buildConfig = true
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
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}

// Tabletin web sayfasından indirilen PC ajanı: kendi kodumuz + saf Python dbus-next.
val packAgent = tasks.register<Zip>("packAgent") {
    val agent = rootProject.file("../media-agent")
    val dbusNext = fileTree(agent.resolve(".venv/lib")) { include("*/site-packages/dbus_next/**/*.py") }
    doFirst { require(!dbusNext.isEmpty) { "media-agent/.venv içinde dbus_next yok (bkz. media-agent/README.md)" } }
    archiveFileName.set("vision_agent.zip")
    destinationDirectory.set(layout.buildDirectory.dir("generated/agentAssets"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(agent) { include("vision_media_agent/**/*.py"); includeEmptyDirs = false }
    from(dbusNext) {
        eachFile { path = path.substring(path.indexOf("dbus_next/")) }
        includeEmptyDirs = false
    }
}
tasks.named("preBuild") { dependsOn(packAgent) }
