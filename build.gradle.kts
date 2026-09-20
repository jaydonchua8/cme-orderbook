plugins {
    java
    id("me.champeau.jmh") version "0.7.3"
}

group = "com.cme"
version = "0.1.0"

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
}

repositories { mavenCentral() }

val sbeVersion = "1.40.2"
val agronaVersion = "2.6.1"
val junitVersion = "5.13.4"

val sbeTool: Configuration by configurations.creating

dependencies {
    sbeTool("uk.co.real-logic:sbe-tool:$sbeVersion")

    implementation("org.agrona:agrona:$agronaVersion")

    testImplementation(platform("org.junit:junit-bom:$junitVersion"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Agrona 2.x reaches jdk.internal.misc.Unsafe directly; any JVM that runs this code needs these flags.
val agronaJvmArgs = listOf(
    "--add-opens", "java.base/jdk.internal.misc=ALL-UNNAMED",
    "--add-opens", "java.base/java.nio=ALL-UNNAMED",
    "--add-opens", "java.base/sun.nio.ch=ALL-UNNAMED",
)

val sbeSchema = layout.projectDirectory.file("schema/templates_FixBinary.xml")
val sbeOutput = layout.buildDirectory.dir("generated/sbe")

val generateSbe by tasks.registering(JavaExec::class) {
    description = "Generates Java codecs from the CME MDP 3.0 SBE schema"
    group = "build"
    inputs.file(sbeSchema)
    outputs.dir(sbeOutput)
    classpath = sbeTool
    mainClass.set("uk.co.real_logic.sbe.SbeTool")
    systemProperty("sbe.output.dir", sbeOutput.get().asFile.absolutePath)
    systemProperty("sbe.target.language", "Java")
    systemProperty("sbe.validation.stop.on.error", "true")
    systemProperty("sbe.validation.warnings.fatal", "false")
    systemProperty("sbe.java.generate.interfaces", "true")
    systemProperty("sbe.generate.precedence.checks", "false")
    args(sbeSchema.asFile.absolutePath)
    doFirst { delete(sbeOutput) }
}

sourceSets.main { java.srcDir(generateSbe) }

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.add("-Xlint:-options")
}

tasks.test {
    useJUnitPlatform()
    jvmArgs(agronaJvmArgs + listOf("-XX:+UseSerialGC", "-Xms512m", "-Xmx512m"))
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

jmh {
    jmhVersion.set("1.37")
    includeTests.set(true) // benchmarks build packets with the test kit's encoders
    warmupIterations.set(3)
    warmup.set("2s")
    iterations.set(5)
    timeOnIteration.set("2s")
    fork.set(1)
    profilers.set(listOf("gc"))
    resultFormat.set("TEXT")
    resultsFile.set(layout.buildDirectory.file("results/jmh/results.txt"))
    jvmArgs.set(agronaJvmArgs + listOf("-Xms1g", "-Xmx1g"))
}
