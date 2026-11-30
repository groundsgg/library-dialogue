import java.io.File
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { kotlin("jvm") }

repositories { mavenCentral() }

kotlin {
    jvmToolchain(25)
    compilerOptions { jvmTarget.set(JvmTarget.JVM_25) }
}

val signatureRuntime by configurations.creating
val boundaryCompilerVersion = providers.provider {
    configurations["kotlinCompilerClasspath"]
        .resolvedConfiguration
        .resolvedArtifacts
        .single {
            it.moduleVersion.id.name == "kotlin-compiler-embeddable"
        }
        .moduleVersion
        .id
        .version
}

dependencies {
    implementation(project(":dialogue-core"))
    implementation("org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.10")
    signatureRuntime("org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.10")
    testImplementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.4.0")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    doFirst { systemProperty("boundary.compilerVersion", boundaryCompilerVersion.get()) }
    dependsOn(":dialogue-core:jar")
    systemProperty(
        "boundary.toolClasspath",
        sourceSets.main.get().output.asPath + File.pathSeparator + signatureRuntime.asPath,
    )
    systemProperty(
        "boundary.coreKotlinOutput",
        project(":dialogue-core")
            .layout
            .buildDirectory
            .dir("classes/kotlin/main")
            .get()
            .asFile
            .absolutePath,
    )
    systemProperty(
        "boundary.coreJar",
        project(":dialogue-core")
            .layout
            .buildDirectory
            .file("libs/dialogue-core-${rootProject.version}.jar")
            .get()
            .asFile
            .absolutePath,
    )
}

dependencyLocking { lockAllConfigurations() }

tasks.withType<JavaExec>().configureEach {
    group = "dialogue assets"
    classpath = sourceSets.main.get().runtimeClasspath
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    workingDir(rootProject.projectDir)
    systemProperty("java.awt.headless", "true")
}

tasks.register<JavaExec>("generateDefaultMetrics") {
    description = "Regenerates the default theme's headless font metrics."
    mainClass.set("GenerateDefaultMetrics")
}

tasks.register<JavaExec>("generateMinecraftAssets") {
    description = "Regenerates the frozen assets for the supported Minecraft profiles."
    mainClass.set("GenerateMinecraftAssets")
}

tasks.register<JavaExec>("checkSupportedSignatures") {
    group = "verification"
    description = "Checks supported Kotlin/Java declarations in explicitly selected SDK artifacts."
    classpath = sourceSets.main.get().output + signatureRuntime
    mainClass.set("gg.grounds.dialogue.tools.SupportedSignatureChecker")
    doFirst { systemProperty("boundary.compilerVersion", boundaryCompilerVersion.get()) }
    args(
        providers
            .gradleProperty("boundaryArguments")
            .map { it.split("\u001f") }
            .orElse(emptyList<String>())
            .get()
    )
}
