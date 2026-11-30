plugins {
    `java-library`
    kotlin("jvm")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":subtitle"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    compileOnly("com.microsoft.onnxruntime:onnxruntime:1.23.2")
    testRuntimeOnly("com.microsoft.onnxruntime:onnxruntime:1.23.2")
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    providers.gradleProperty("opusBenchmark").orNull?.let {
        systemProperty("subflow.opusBenchmark", it)
    }
    providers.gradleProperty("opusBenchmarkMode").orNull?.let {
        systemProperty("subflow.opusBenchmarkMode", it)
    }
    val modelDirectory = providers.gradleProperty("opusSmokeDirectory").orNull
    if (modelDirectory != null) {
        inputs.dir(modelDirectory)
        systemProperty("subflow.opusSmokeDirectory", modelDirectory)
    }
}
