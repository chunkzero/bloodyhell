plugins { application }

repositories { mavenCentral() }

dependencies {
    implementation("dev.hollowcube:polar:1.17.1")
    implementation("net.minestom:minestom:2026.12.08a-26.4")
    compileOnly("it.unimi.dsi:fastutil:8.5.12")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.17")
}

java { toolchain.languageVersion = JavaLanguageVersion.of(25) }

application {
    mainClass = "Bench"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

layout.buildDirectory = file(System.getenv("BUILD_DIR") ?: "build")
