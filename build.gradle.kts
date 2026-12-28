plugins {
    java
}

group = "dev.austech"
version = "1.0.0"

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(8))
}

repositories {
    mavenCentral()
    maven("https://repo.hpfxd.com/releases/")
}

dependencies {
    compileOnly("org.hotswapagent:hotswap-agent-core:1.4.1")
    compileOnly("org.spigotmc:spigot-api:1.8.8-R0.1-SNAPSHOT")

    testImplementation("org.hotswapagent:hotswap-agent-core:1.4.1")
    testImplementation("org.spigotmc:spigot-api:1.8.8-R0.1-SNAPSHOT")
    testImplementation(platform("org.junit:junit-bom:5.10.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

tasks.jar {
    manifest {
        attributes(
            "Premain-Class" to "dev.austech.cosmohotswap.CosmoHotswapAgent",
            "Agent-Class" to "dev.austech.cosmohotswap.CosmoHotswapAgent",
            "Can-Redefine-Classes" to "true",
            "Can-Retransform-Classes" to "true",
            "Implementation-Title" to project.name,
            "Implementation-Version" to project.version
        )
    }
}

tasks.test {
    useJUnitPlatform()
}
