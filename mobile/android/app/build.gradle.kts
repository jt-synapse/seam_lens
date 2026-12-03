import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

fun publicOrigin(property: String): String {
    val value = providers.gradleProperty(property).orNull.orEmpty().trimEnd('/')
    if (value.isEmpty()) return "\"\""
    val uri = URI(value)
    val localStaging = property == "seamlens.stagingOrigin" && uri.scheme == "http" &&
        uri.host in setOf("127.0.0.1", "10.0.2.2", "localhost")
    require((uri.scheme == "https" || localStaging) && uri.host != null && uri.userInfo == null &&
        uri.path.isEmpty() && uri.query == null && uri.fragment == null) {
        "$property must be an HTTPS origin"
    }
    return "\"${uri.toASCIIString()}\""
}

val repository = rootProject.file("../..")
val contractsDirectory = repository.resolve("contracts/mobile/v1")
abstract class StageFixtureAssets : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val contracts: DirectoryProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val publicAssets: DirectoryProperty
    @get:OutputDirectory abstract val output: DirectoryProperty
    @get:javax.inject.Inject abstract val fs: FileSystemOperations

    @TaskAction fun stage() {
        val mediaPath = Regex(""""(/catalog-media/[^"\\]+)"""")
        val json = contracts.get().asFile.listFiles().orEmpty().filter { it.extension == "json" }
        val paths = json.flatMap { f ->
            mediaPath.findAll(f.readText()).map { it.groupValues[1].removePrefix("/") }.toList()
        }.toSet()
        fs.sync {
            from(contracts) { include("*.json") }
            from(publicAssets) { include(paths) }
            includeEmptyDirs = false
            into(output)
        }
    }
}
androidComponents.onVariants(androidComponents.selector().withFlavor("environment" to "fixture")) { variant ->
    val assets = tasks.register<StageFixtureAssets>("stage" + variant.name.replaceFirstChar(Char::uppercase) + "Examples") {
        this.contracts.fileValue(contractsDirectory)
        publicAssets.fileValue(repository.resolve("public"))
    }
    variant.sources.assets?.addGeneratedSourceDirectory(assets, StageFixtureAssets::output)
}

android {
    namespace = "studio.seamlens.mobile"
    compileSdk = 36
    defaultConfig {
        applicationId = "studio.seamlens.mobile"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    flavorDimensions += "environment"
    productFlavors {
        create("fixture") {
            dimension = "environment"
            applicationIdSuffix = ".fixture"
            buildConfigField("String", "API_ORIGIN", "\"\"")
        }
        create("staging") {
            dimension = "environment"
            applicationIdSuffix = ".staging"
            buildConfigField("String", "API_ORIGIN", publicOrigin("seamlens.stagingOrigin"))
        }
        create("production") {
            dimension = "environment"
            buildConfigField("String", "API_ORIGIN", publicOrigin("seamlens.productionOrigin"))
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    sourceSets.getByName("test").resources.srcDir(contractsDirectory)
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2025.04.01")
    implementation(bom)
    androidTestImplementation(bom)
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}


val productionOrigin = providers.gradleProperty("seamlens.productionOrigin").orElse("")
val verifyReleaseOrigin = tasks.register("verifyProductionOrigin") {
    inputs.property("origin", productionOrigin)
    doLast {
        check(productionOrigin.get().isNotBlank()) {
            "Set -Pseamlens.productionOrigin=https://YOUR-DEPLOYMENT before bundling the production app."
        }
    }
}
tasks.matching { it.name == "preProductionReleaseBuild" }.configureEach { dependsOn(verifyReleaseOrigin) }
