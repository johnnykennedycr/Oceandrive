import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val signingProps = Properties().apply {
    val f = rootProject.file("private/signing.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

fun signingValue(env: String, key: String, fallback: String): String =
    System.getenv(env) ?: signingProps.getProperty(key) ?: fallback

android {
    namespace = "com.overdrive.launcher"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.overdrive.launcher"
        minSdk = 28
        targetSdk = 25
        // The official launcher is versionCode 1; OceanLauncher starts above it and bumps per UI release.
        versionCode = (project.findProperty("oceanlauncherVersionCode") as? String)?.toIntOrNull() ?: 18
        versionName = (project.findProperty("oceanlauncherVersionName") as? String) ?: "0.7.10"
    }

    signingConfigs {
        create("release") {
            storeFile = file(signingValue("KEYSTORE_FILE", "storeFile", "release.jks"))
            storePassword = signingValue("KEYSTORE_PASSWORD", "storePassword", "")
            keyPassword = signingValue("KEY_PASSWORD", "keyPassword", "")
            keyAlias = signingValue("KEY_ALIAS", "keyAlias", "key0")
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions { jvmTarget = "11" }
    lint { abortOnError = false }
}

dependencies {
    implementation(project(":launcher-contracts"))
    implementation(project(":glasskit"))
    implementation(libs.androidx.core.ktx)
}

// Export tasks consumed by :app's BundleLauncherApk task:
// build/bundle-export/<buildType>/launcher.apk + output-metadata.json.
fun registerExportTask(buildType: String) {
    val cap = buildType.replaceFirstChar { it.uppercase() }
    tasks.register("export${cap}Apk") {
        dependsOn("assemble${cap}")
        val outDir = layout.buildDirectory.dir("bundle-export/$buildType")
        val outputRoot = layout.buildDirectory.dir("outputs/apk/$buildType")
        val versionCode = android.defaultConfig.versionCode
        val versionName = android.defaultConfig.versionName
        doLast {
            val apkRoot = outputRoot.get().asFile
            val apk = apkRoot.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".apk") && !it.name.contains("unsigned") }
                .maxByOrNull { it.lastModified() }
                ?: throw GradleException("No signed launcher APK under $apkRoot")
            val dir = outDir.get().asFile
            dir.mkdirs()
            apk.copyTo(File(dir, "launcher.apk"), overwrite = true)
            File(dir, "output-metadata.json").writeText(
                """
                {
                  "version": 3,
                  "artifactType": { "type": "APK", "kind": "Directory" },
                  "applicationId": "com.overdrive.launcher",
                  "variantName": "$buildType",
                  "elements": [
                    {
                      "type": "SINGLE",
                      "filters": [ { "filterType": "ABI", "value": "arm64-v8a" } ],
                      "attributes": [],
                      "versionCode": $versionCode,
                      "versionName": "$versionName",
                      "outputFile": "launcher.apk"
                    }
                  ]
                }
                """.trimIndent()
            )
        }
    }
}
registerExportTask("debug")
registerExportTask("release")
