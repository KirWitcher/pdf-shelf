plugins { id("com.android.application") version "9.5.1" }

android {
    namespace = "dev.kiril.pdf"
    compileSdk { version = release(37) }
    defaultConfig {
        applicationId = "dev.kiril.pdf"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "1.1.0"
    }
    packaging {
        resources {
            merges += setOf("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES")
        }
    }
}

dependencies {
    implementation("org.apache.poi:poi-scratchpad:5.5.1")
}
