import java.util.Locale

Locale.setDefault(Locale.US)

plugins {
    id("com.android.application") version "8.13.2" apply false
    // Kept in lockstep — the Compose compiler plugin is versioned with Kotlin itself.
    // Both were bumped from 2.0.21 for Phase 2: litertlm-android pulls in
    // kotlin-stdlib/kotlin-reflect 2.2.21, and a 2.0.21 compiler refuses to read
    // 2.2.0 metadata ("Module was compiled with an incompatible version of Kotlin").
    id("org.jetbrains.kotlin.android") version "2.2.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21" apply false
}
