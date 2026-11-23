plugins { id("com.android.application") version "9.5.1" }

android {
    namespace = "dev.kiril.pdf"
    compileSdk { version = release(37) }
    defaultConfig {
        applicationId = "dev.kiril.pdf"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
}
