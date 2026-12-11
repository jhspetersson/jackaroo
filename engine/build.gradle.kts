import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { kotlin("jvm") }

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.add("-Xjdk-release=17")
    }
}
dependencies { testImplementation(kotlin("test")) }
tasks.test { useJUnitPlatform() }

// Desktop runner for development:  gradlew :engine:runServer -PserverArgs="--dev --humans=1 --port=8080"
tasks.register<JavaExec>("runServer") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("jackaroo.server.MainKt")
    args = ((project.findProperty("serverArgs") as String?) ?: "").split(" ").filter { it.isNotBlank() }
}
