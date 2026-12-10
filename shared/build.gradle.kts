plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
    alias(libs.plugins.kotlin.serialization)
}

@OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)
kotlin {
    jvmToolchain(17)
    compilerOptions.freeCompilerArgs.add("-Xexpect-actual-classes")

    android {
        namespace = "com.aditya.houseledger.shared"
        compileSdk = 36
        minSdk = 26
    }
    jvm("desktop")

    applyDefaultHierarchyTemplate {
        common {
            group("jvmShared") {
                withAndroidTarget()
                withJvm()
            }
        }
    }

    sourceSets {
        // The jvmShared group's withAndroidTarget() does not pick up the new com.android.kotlin.multiplatform.library
        // target, so the Android compilation would miss jvmSharedMain (RestorePointManager, SqliteFiles, backup codec).
        androidMain {
            kotlin.srcDir("src/jvmSharedMain/kotlin")
        }
        commonMain.dependencies {
            implementation(libs.androidx.room.runtime.kmp)
            implementation(libs.androidx.sqlite.bundled)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json.new)
            implementation(libs.kotlinx.datetime)
            implementation(libs.koin.core)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    add("kspAndroid", libs.androidx.room.compiler.kmp)
    add("kspDesktop", libs.androidx.room.compiler.kmp)
}
