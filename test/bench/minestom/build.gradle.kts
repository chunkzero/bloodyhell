plugins { application }

repositories { mavenCentral() }

dependencies {
    implementation("net.minestom:minestom:2026.12.17a-26.4.1")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.20")
}

java { toolchain.languageVersion = JavaLanguageVersion.of(25) }

application { mainClass = "bench.Crowd" }
