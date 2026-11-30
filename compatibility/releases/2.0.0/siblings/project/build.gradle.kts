plugins { java }

repositories { mavenCentral() }

java { toolchain.languageVersion.set(JavaLanguageVersion.of(25)) }

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.4.0")
    implementation("net.minestom:minestom:2026.10.07-26.2")
    implementation("net.minestom:testing:2026.10.07-26.2")
    implementation(platform("org.junit:junit-bom:5.13.4"))
    implementation("org.junit.jupiter:junit-jupiter")
    implementation("org.junit.platform:junit-platform-launcher")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.17")
}

dependencyLocking { lockAllConfigurations() }

tasks.register("writeProbeDependencies") {
    val destination = providers.gradleProperty("probeClasspath")
    inputs.files(configurations.runtimeClasspath)
    outputs.file(destination)
    doLast {
        file(destination.get())
            .writeText(
                configurations.runtimeClasspath
                    .get()
                    .files
                    .sortedBy { it.name }
                    .joinToString(System.lineSeparator()) { it.absolutePath }
            )
    }
}
