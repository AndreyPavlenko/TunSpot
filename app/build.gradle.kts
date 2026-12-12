import java.util.Properties

plugins {
	alias(libs.plugins.androidApplication)
	alias(libs.plugins.kotlinCompose)
}

val localProps =
	Properties().apply {
		rootProject
			.file("local.properties")
			.takeIf { it.isFile }
			?.inputStream()
			?.use { load(it) }
	}

android {
	namespace = "me.aap.tunspot"
	compileSdk {
		val (major, minor) =
			libs.versions.android.compileSdk
				.get()
				.split('.')
				.map(String::toInt)
		version = release(major) { minorApiLevel = minor }
	}
	ndkVersion =
		libs.versions.android.ndk
			.get()

	defaultConfig {
		applicationId = "me.aap.tunspot"
		minSdk =
			libs.versions.android.minSdk
				.get()
				.toInt()
		targetSdk =
			libs.versions.android.targetSdk
				.get()
				.toInt()
		versionCode = 1
		versionName = "1.0.0"

		ndk {
			abiFilters += "arm64-v8a"
		}
		externalNativeBuild {
			cmake {
				cppFlags += listOf("-std=c++20", "-O2", "-fno-exceptions", "-fno-rtti")
			}
		}
	}

	if (localProps["storeFile"] != null) {
		signingConfigs {
			create("release") {
				storeFile = file(localProps["storeFile"] as String)
				storePassword = localProps.getProperty("storePassword")
				keyAlias = localProps.getProperty("keyAlias")
				keyPassword = localProps.getProperty("keyPassword")
			}
		}
	}

	buildTypes {
		getByName("debug") {
			if (localProps["storeFile"] != null) {
				signingConfig = signingConfigs.getByName("release")
			}
		}
		getByName("release") {
			if (localProps["storeFile"] != null) {
				signingConfig = signingConfigs.getByName("release")
			}
		}
	}

	buildFeatures {
		aidl = true
		compose = true
	}

	compileOptions {
		sourceCompatibility = JavaVersion.VERSION_17
		targetCompatibility = JavaVersion.VERSION_17
	}

	externalNativeBuild {
		cmake {
			path = file("src/main/cpp/CMakeLists.txt")
			version = "3.22.1"
		}
	}
}

kotlin {
	compilerOptions {
		jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
	}
}

dependencies {
	implementation(libs.androidx.core.ktx)
	implementation(libs.androidx.activity.compose)
	implementation(libs.androidx.compose.ui)
	implementation(libs.androidx.compose.foundation)
	implementation(libs.androidx.compose.material3)
	implementation(libs.androidx.compose.ui.tooling.preview)
	implementation(libs.hiddenapibypass)
	debugImplementation(libs.androidx.compose.ui.tooling)
	testImplementation(libs.junit)
}
